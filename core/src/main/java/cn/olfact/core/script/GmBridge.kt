package cn.olfact.core.script

import cn.olfact.core.api.DownloadCenter
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.core.b4.B4Log
import cn.olfact.core.net.AppDns
import cn.olfact.core.network.ResponseTooLargeException
import cn.olfact.core.network.requireAtMost
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GM_* 桥：**不引 QuickJS**（TECH-PLAN §7 的决定）。
 *
 * 注入顺序：先注 [prelude]（定义 GM_* 全局与 `__olfactGmBridge.dispatch` 调用点），
 * 再注用户脚本体，两者在同一个 IIFE 里，GM_* 是局部变量，多脚本互不覆盖。
 * 同步方法立即返回字符串；`GM_xmlhttpRequest` 走线程池，完成后用 [emit] 把结果打回页面。
 *
 * 原生安全边界：WebView 的固定名对象由 [GmJsInterface] 包装，页面必须同时给出本 WebView
 * 专属的随机 capability；每个 WebView 使用自己的 [GmBridge]（或至少自己的 interface/emit），
 * 异步回包通过该实例或调用时传入的 emit 回到发起它的页面。
 *
 * @param clipboard 原生剪贴板写入回调，参数是脚本文本。
 * @param cookies 返回该 URL 的 Cookie 请求头原文；XHR 未显式给 Cookie 且未设 anonymous 时使用。
 * @param notifications 原生通知回调，参数依次是标题、正文。
 */
class GmBridge(
    private val values: GmValueStore,
    private val http: OkHttpClient,
    private val emit: (String) -> Unit,
    private val logger: (String) -> Unit = {},
    /** 关闭后脚本照常执行，但不注入 GM_* 全局（对应设置里的「GM_* 原生桥」）。 */
    private val gmEnabled: () -> Boolean = { true },
    private val clipboard: (String) -> Unit = {},
    private val cookies: (String) -> String? = { null },
    private val notifications: (String, String) -> Unit = { _, _ -> },
    /** `GM_registerMenuCommand` 的注册表；脚本页/浏览器菜单共用同一个实例。 */
    private val menus: ScriptMenuStore = ScriptMenuStore.shared
) {

    private val json = Json { ignoreUnknownKeys = true }

    private val executor: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "olfact-gm-xhr").apply { isDaemon = true }
    }

    private val calls = HashSet<Call>()
    @Volatile private var closed = false

    /** 进行中的 XHR 请求：key = "scriptId:callId"，用于 `abort` 方法取消并回传 onabort。 */
    private data class PendingXhr(
        @Volatile var call: Call,
        val emit: (String) -> Unit,
        val cancelled: AtomicBoolean = AtomicBoolean(false)
    )

    private val pending = HashMap<String, PendingXhr>()

    /** 在请求任务真正开始前就收到的 abort（脚本同步调用 abort() 的常见情况）；有界，避免泄漏。 */
    private val earlyAborts = LinkedHashSet<String>()

    /** 已终止（完成/取消）的 callId 有界集合，用于区分「排队中」与「已经结束」。 */
    private val finished = LinkedHashSet<String>()

    /**
     * 进行中的 GM_download：key = "scriptId:callId"。
     *
     * 下载中心入队不返回任务 id，[beforeIds] 记录入队前的任务 id 集合，轮询时优先
     * 匹配「同 URL 的新任务」；只有队列去重到既有活动任务时才回退到同 URL 活动任务。
     */
    private data class PendingDownload(
        val scriptId: String,
        val callId: String,
        val url: String,
        val beforeIds: Set<String>,
        val emit: (String) -> Unit,
        val startedAt: Long = System.currentTimeMillis(),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var taskId: String? = null,
        @Volatile var lastLoaded: Long = -1L,
        @Volatile var lastTotal: Long = -1L,
        @Volatile var lastState: DownloadState? = null
    )

    private val pendingDownloads = HashMap<String, PendingDownload>()

    /** 单线程轮询下载中心的任务快照；只有存在进行中的下载时才需要它干活。 */
    private val downloadPoller: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "olfact-gm-download").apply { isDaemon = true }
        }
    private var downloadPollerStarted = false

    /**
     * `GM_download` 入队回调：入参是页面传来的 details JSON，返回 null 表示已入队，
     * 否则返回给 onerror 的错误文案。由 ScriptSourceImpl 在装配时接到下载中心上。
     *
     * 仅做同步入队、不跟踪结果；保留给旧接线与单测使用。设置 [downloadCenter] 后
     * 优先走带进度/完成/取消跟踪的新路径。
     */
    @Volatile
    var downloadHandler: ((String) -> String?)? = null

    /**
     * `GM_download` 的下载中心提供者。设置后 GmBridge 自己校验、入队并跟踪任务状态：
     * onloadstart（入队）→ onprogress（字节/分段变化）→ onload（完成）/ onerror（失败），
     * abort 时通过 [DownloadCenter.remove] 取消并移除记录。由 ScriptSourceImpl 装配。
     */
    @Volatile
    var downloadCenter: (() -> DownloadCenter?)? = null

    /** `GM_getResourceText`：按 `@resource` URL 读缓存文本；null = 未缓存/不可用。 */
    @Volatile
    var resourceText: ((String) -> String?)? = null

    /** `GM_getResourceURL`：按 `@resource` URL 生成 data URL；null = 未缓存/不可用。 */
    @Volatile
    var resourceDataUrl: ((String) -> String?)? = null

    /**
     * `GM_openInTab(url, options)` 的原生开标签钩子。
     *
     * 由宿主（WebBrowserSurface）在装配时设置，例如 `source.bridge.openTab = { url -> openInNewTab(url) }`；
     * 未设置时页面侧回退到 `window.open`。返回 true 表示已打开；false 或抛异常时
     * `GM_openInTab` 返回非空错误字符串。只允许 http/https（在 dispatch 中再次校验）。
     */
    @Volatile
    var openTab: ((String) -> Boolean)? = null

    fun shutdown() {
        synchronized(calls) {
            closed = true
            calls.forEach { it.cancel() }
        }
        synchronized(pending) {
            pending.values.forEach { it.cancelled.set(true) }
            pending.clear()
            earlyAborts.clear()
            finished.clear()
        }
        synchronized(pendingDownloads) {
            pendingDownloads.values.forEach { it.cancelled.set(true) }
            pendingDownloads.clear()
        }
        downloadPoller.shutdownNow()
        executor.shutdownNow()
    }

    // ------------------------------------------------------------- 注入代码

    /**
     * IIFE 最前面的运行时守卫：`@noframes` 顶层判断 + 当前 frame URL 规则判断。
     *
     * 后者放在包装内部执行，不改变脚本顶层变量/函数可见性；当前 frame 不命中
     * `@match/@include/@exclude` 时直接 return，避免同源 iframe 绕过完整 URL 语义。
     */
    private fun frameGuardPrefix(script: UserScript): String = buildString {
        if (script.noFrames) append("if (window.top !== window) return;\n")
        append(ScriptFrameGuard.guard(script))
    }

    fun prelude(script: UserScript, capability: String = ""): String {
        val meta = buildJsonObject {
            put("name", JsonPrimitive(script.name))
            put("namespace", JsonPrimitive(script.namespace))
            put("version", JsonPrimitive(script.version))
            put("description", JsonPrimitive(script.description))
            put("author", JsonPrimitive(script.author))
            put("icon", JsonPrimitive(script.icon))
            put("matches", JsonArray(script.matches.map { JsonPrimitive(it) }))
            put("includes", JsonArray(script.includes.map { JsonPrimitive(it) }))
            put("excludes", JsonArray(script.excludes.map { JsonPrimitive(it) }))
            put("grants", JsonArray(script.grants.map { JsonPrimitive(it) }))
            put("grant", JsonArray(script.grants.map { JsonPrimitive(it) }))
            put("requires", JsonArray(script.requires.map { JsonPrimitive(it) }))
            put(
                "resources",
                JsonArray(script.resources.map {
                    buildJsonObject {
                        put("name", JsonPrimitive(it.name))
                        put("url", JsonPrimitive(it.url))
                    }
                })
            )
            put("runAt", JsonPrimitive(script.runAt.metaName))
            put("run-at", JsonPrimitive(script.runAt.metaName))
            put("noframes", JsonPrimitive(script.noFrames))
            put("noFrames", JsonPrimitive(script.noFrames))
            put("hasGmApi", JsonPrimitive(script.hasGmApi))
            script.sourceUrl?.let { put("source", JsonPrimitive(it)) }
            script.updateUrl?.let { put("updateURL", JsonPrimitive(it)) }
            script.downloadUrl?.let { put("downloadURL", JsonPrimitive(it)) }
        }.toString()
        val replacements = mapOf(
            "%SCRIPT_ID%" to jsString(script.id),
            "%SCRIPT_META%" to meta,
            "%CAPABILITY%" to jsString(capability)
        )
        val body = Regex("%SCRIPT_ID%|%SCRIPT_META%|%CAPABILITY%")
            .replace(PRELUDE_BODY) { match -> replacements[match.value] ?: match.value }
        return buildString(body.length + 96) {
            append("(function(){\n")
            append(frameGuardPrefix(script))
            append(body)
        }
    }

    /** prelude（未闭合的 IIFE）+ 脚本体 + 收尾。 */
    fun wrap(script: UserScript, body: String, capability: String = ""): String {
        val grantNone = script.grants.any { it.trim().equals("none", ignoreCase = true) }
        if (!gmEnabled() || grantNone) {
            // 关掉 GM 桥或 @grant none 时仍执行脚本体，只是不暴露 GM_* 与主动能力。
            return buildString(body.length + 160) {
                append("(function(){\n")
                append(frameGuardPrefix(script))
                append("try {\n")
                append(body)
                append("\n} catch (__olfactErr) { if (window.console) { try { console.error('[olfact]', __olfactErr); } catch (e) {} } }\n})();\n")
            }
        }
        return buildString(body.length + 8192) {
            append(prelude(script, capability))
            append("\ntry {\n")
            append(body)
            append(
                "\n} catch (__olfactErr) {" +
                    " try { if (window.console && console.error) console.error('[olfact]', __olfactErr); } catch (e) {}" +
                    " try { if (__bridge) __call(\"log\", [\"[olfact] 脚本异常: \" + (__olfactErr && __olfactErr.stack ? __olfactErr.stack : __olfactErr)]); } catch (e) {}" +
                    " }\n"
            )
            append("})();\n")
        }
    }

    /**
     * document-start 引导脚本：在页面脚本运行前锁定原生桥与回包入口。
     * 旧实现把 `window.__olfactGmBridge` 和 `__olfactGmResolve` 留给页面可写，
     * 页面脚本可在用户脚本注入前替换它们，窃取带 Cookie 的 GM_xhr 回包或 capability。
     * 这里在页面脚本前捕获原生对象，并把桥、回调和回包函数定义成不可写属性。
     *
     * 故意**不检查** [gmEnabled]：document-start 的引导脚本只锁原生对象、不暴露任何
     * capability；若页面加载中途才打开 GM 开关，document-end/idle 注入的 prelude 会按
     * 当时的开关生成并带 capability。此时若 document-start 没先锁住桥，页面脚本可以在
     * 这段窗口里替换 `__olfactGmBridge` 再拿到 capability。是否返回引导脚本由调用方
     * 按「本页有任一阶段脚本命中」决定（见 `ScriptSourceImpl.gmBootstrapFor`）。
     */
    fun bootstrapScript(): String? = BOOTSTRAP_JS

    // --------------------------------------------------------------- 分发

    /**
     * 供 `@JavascriptInterface` 调用。返回的字符串会原样成为 JS 字符串（JS 侧自行 JSON.parse）。
     * [emit] 供每次 WebView/文档路由传入；仅 XHR 的异步回包使用，缺省仍用构造时的 emit。
     */
    fun dispatch(
        scriptId: String,
        callId: String,
        method: String,
        argsJson: String,
        emit: ((String) -> Unit)? = null,
        openTab: ((String) -> Boolean)? = null,
    ): String {
        if (closed || !gmEnabled()) return ""
        val args: JsonArray = runCatching { json.parseToJsonElement(argsJson).jsonArray }
            .getOrElse { JsonArray(emptyList()) }
        return when (method) {
            "get" -> values.get(scriptId, args.stringArg(0))
            "set" -> {
                values.set(scriptId, args.stringArg(0), args.rawArg(1) ?: "null")
                ""
            }
            "delete" -> {
                values.delete(scriptId, args.stringArg(0))
                ""
            }
            "keys" -> JsonArray(values.keys(scriptId).map { JsonPrimitive(it) }).toString()
            "log" -> {
                val msg = args.stringArg(0)
                logger(msg)
                B4Log.d("GmBridge", msg)
                ""
            }
            "xhr" -> {
                startXhr(scriptId, callId, args.rawArg(0) ?: "{}", emit ?: this.emit)
                ""
            }
            "xhrAbort" -> {
                abortXhr(scriptId, callId, args.stringArg(0))
                ""
            }
            "openTab" -> {
                val url = args.stringArg(0).trim()
                val scheme = url.substringBefore(':', "").lowercase()
                if (scheme != "http" && scheme != "https") {
                    "只支持 http/https 地址"
                } else {
                    val handler = openTab ?: this.openTab
                    if (handler == null) {
                        "打开新标签页的服务未接入"
                    } else {
                        val opened = runCatching { handler(url) }.getOrDefault(false)
                        if (opened) "" else "无法打开新标签页"
                    }
                }
            }
            "clipboard" -> {
                clipboard(args.stringArg(0))
                ""
            }
            "notification" -> {
                notifications(args.stringArg(0), args.stringArg(1))
                ""
            }
            "download" -> {
                val centerProvider = downloadCenter
                val handler = downloadHandler
                when {
                    centerProvider != null -> startDownload(
                        scriptId,
                        callId,
                        args.rawArg(0) ?: "{}",
                        emit ?: this.emit,
                        centerProvider
                    )
                    handler != null -> {
                        // 旧接线：null = 已入队；非空 = 给页面 onerror 的错误文案。
                        handler(args.rawArg(0) ?: "{}") ?: ""
                    }
                    else -> "下载服务未接入：当前版本无法保存文件"
                }
            }
            "downloadAbort" -> {
                abortDownload(scriptId, callId, args.stringArg(0), emit ?: this.emit)
                ""
            }
            "menuRegister" -> {
                val caption = args.stringArg(0)
                val pageUrl = args.stringArg(1)
                val scriptName = args.stringArg(2)
                menus.register(scriptId, scriptName, caption, pageUrl) ?: ""
            }
            "menuUnregister" -> {
                menus.unregister(args.stringArg(0))
                ""
            }
            "resourceText" -> {
                val url = args.stringArg(0)
                val text = url.takeIf { it.isNotEmpty() }?.let { resourceText?.invoke(it) }
                if (text == null) "" else jsString(text)
            }
            "resourceUrl" -> {
                val url = args.stringArg(0)
                val dataUrl = url.takeIf { it.isNotEmpty() }?.let { resourceDataUrl?.invoke(it) }
                if (dataUrl == null) "" else jsString(dataUrl)
            }
            else -> ""
        }
    }

    /**
     * 启动一次 XHR。
     *
     * 事件顺序（与 Tampermonkey / XHR 习惯一致）：
     * onloadstart → onprogress* → onload/onerror/ontimeout/onabort → onloadend。
     * 取消后不再发送任何事件（包括 onloadend，由 onabort 的回包承担）。
     */
    private fun startXhr(scriptId: String, callId: String, detailsJson: String, emit: (String) -> Unit) {
        executor.execute {
            val key = "$scriptId:$callId"
            var cancelled = AtomicBoolean(false)
            val started = AtomicBoolean(false)
            var responseType = ""
            var emitEvent: (String) -> Unit = {}
            try {
                synchronized(pending) {
                    if (earlyAborts.remove(key)) return@execute
                }
                val parsed = runCatching { json.parseToJsonElement(detailsJson).jsonObject }.getOrNull()
                    ?: throw IllegalArgumentException("details 不是对象")
                responseType = parsed["responseType"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                // 真实页面走 __olfact* 布尔标记（函数不能 JSON 序列化）；直接调 dispatch 的调用方
                // 也可以用 onloadstart/onprogress 字段表达同样的意图。
                val wantStart = parsed["__olfactStart"]?.jsonPrimitive?.booleanOrNull == true ||
                    (parsed["onloadstart"] != null && parsed["onloadstart"] != JsonNull)
                val wantProgress = parsed["__olfactProgress"]?.jsonPrimitive?.booleanOrNull == true ||
                    (parsed["onprogress"] != null && parsed["onprogress"] != JsonNull)
                val url = parsed["url"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("缺少 url")
                val method = (parsed["method"]?.jsonPrimitive?.contentOrNull ?: "GET").uppercase()
                val dataElement = parsed["data"]
                val data = when (dataElement) {
                    null, JsonNull -> null
                    is JsonPrimitive -> if (dataElement.isString) dataElement.content else dataElement.toString()
                    else -> dataElement.toString()
                }
                val headers = parsed["headers"] as? JsonObject
                val explicitContentType = headers?.entries
                    ?.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                    ?.value as? JsonPrimitive
                val explicitCookie = headers?.keys?.any { it.equals("Cookie", ignoreCase = true) } == true
                val anonymous = parsed["anonymous"]?.jsonPrimitive?.booleanOrNull == true

                val builder = Request.Builder().url(url)
                headers?.forEach { (k, v) ->
                    (v as? JsonPrimitive)?.contentOrNull?.let { builder.header(k, it) }
                }
                if (!explicitCookie && !anonymous) {
                    cookies(url)?.takeIf { it.isNotBlank() }?.let { builder.header("Cookie", it) }
                }
                val body = when {
                    data == null -> null
                    method == "GET" || method == "HEAD" -> null
                    else -> {
                        val defaultType = if (dataElement is JsonObject || dataElement is JsonArray) {
                            "application/json"
                        } else {
                            "application/x-www-form-urlencoded"
                        }
                        val contentType = explicitContentType?.contentOrNull?.let { it.toMediaTypeOrNull() }
                            ?: defaultType.toMediaTypeOrNull()
                        data.toRequestBody(contentType)
                    }
                }
                builder.method(method, body)

                val timeout = parsed["timeout"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                val deadline = timeout?.takeIf { it > 0 }?.let {
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(it)
                }
                fun clientForHop(): OkHttpClient {
                    return http.newBuilder()
                        // 自动重定向会在我们的策略之前执行，必须每跳显式关闭。
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .apply {
                            val end = deadline ?: return@apply
                            val remaining = end - System.nanoTime()
                            if (remaining <= 0L) throw SocketTimeoutException("GM_xmlhttpRequest timeout")
                            callTimeout(remaining, TimeUnit.NANOSECONDS)
                        }
                        .build()
                }

                val call = clientForHop().newCall(builder.build())
                val requestCalls = linkedSetOf(call)
                val isBinary = responseType == "arraybuffer" || responseType == "blob"
                val rawEmit = emit
                var cancelledRef: AtomicBoolean? = null
                emitEvent = { js ->
                    val state = cancelledRef
                    if (state == null || !state.get()) runCatching { rawEmit(js) }
                }
                synchronized(calls) {
                    check(!closed) { "GM bridge closed" }
                    calls.add(call)
                }
                synchronized(pending) {
                    if (closed) {
                        synchronized(calls) { calls.remove(call) }
                        throw IllegalStateException("GM bridge closed")
                    }
                    // abort 恰好发生在「检查 earlyAborts」之后、登记 pending 之前：onabort 已经由
                    // abortXhr 回传过，这里只需取消这次调用并退出，不能再发任何事件。
                    if (earlyAborts.remove(key)) {
                        synchronized(calls) { calls.remove(call) }
                        if (finished.size >= MAX_FINISHED_KEYS) finished.remove(finished.first())
                        finished.add(key)
                        runCatching { call.cancel() }
                        return@execute
                    }
                    val state = AtomicBoolean(false)
                    cancelled = state
                    cancelledRef = state
                    pending[key] = PendingXhr(call, rawEmit, state)
                }
                started.set(true)
                if (wantStart) {
                    val start = """{"readyState":1,"status":0,"statusText":"","responseHeaders":"","responseText":"","loaded":0,"total":0,"lengthComputable":false}"""
                    resolveEvent(callId, start, emitEvent)
                }
                var resultPayload: String? = null
                try {
                    var currentRequest = builder.build()
                    for (hop in 0..GmHttpPolicy.MAX_REDIRECTS) {
                        if (cancelled.get()) break
                        currentRequest = if (anonymous) {
                            GmHttpPolicy.stripCookies(currentRequest)
                        } else if (!explicitCookie) {
                            val cookie = cookies(currentRequest.url.toString())?.takeIf { it.isNotBlank() }
                            currentRequest.newBuilder().apply {
                                if (cookie == null) removeHeader("Cookie") else header("Cookie", cookie)
                            }.build()
                        } else {
                            currentRequest
                        }
                        val activeCall = clientForHop().newCall(currentRequest)
                        requestCalls += activeCall
                        synchronized(calls) {
                            check(!closed) { "GM bridge closed" }
                            calls.add(activeCall)
                        }
                        // 换跳与 abort 在同一个 pending 锁内交接，不能取消旧 Call 后还发出下一站。
                        val accepted = synchronized(pending) {
                            val entry = pending[key]
                            if (closed || cancelled.get() || entry == null) {
                                false
                            } else {
                                entry.call = activeCall
                                true
                            }
                        }
                        if (!accepted) {
                            cancelled.set(true)
                            runCatching { activeCall.cancel() }
                            break
                        }
                        val followUp = activeCall.execute().use { resp ->
                            val next = GmHttpPolicy.followUpRequest(resp)
                            if (next != null) return@use next
                            val headerText = resp.headers.joinToString("\n") { "${it.first}: ${it.second}" }
                            val contentType = resp.header("Content-Type").orEmpty()
                            val responseBody = resp.body
                            val declaredLength = responseBody.contentLength().takeIf { it >= 0 }
                            if (declaredLength != null && declaredLength > MAX_RESPONSE_BYTES) {
                                throw ResponseTooLargeException(MAX_RESPONSE_BYTES)
                            }
                            // 流式读取：一边下载一边回传 onprogress（loaded/total/lengthComputable）。
                            val out = java.io.ByteArrayOutputStream(
                                (declaredLength ?: 8192L).coerceAtMost(256L * 1024).toInt()
                            )
                            val buffer = ByteArray(16 * 1024)
                            var loaded = 0L
                            var lastProgress = 0L
                            fun progressPayload() = buildString(160) {
                                append("{\"readyState\":3,\"status\":").append(resp.code)
                                append(",\"statusText\":").append(jsString(resp.message))
                                append(",\"finalUrl\":").append(jsString(resp.request.url.toString()))
                                append(",\"responseHeaders\":").append(jsString(headerText))
                                append(",\"loaded\":").append(loaded)
                                append(",\"total\":").append(declaredLength ?: 0L)
                                append(",\"lengthComputable\":").append(declaredLength != null)
                                append('}')
                            }
                            responseBody.byteStream().use { input ->
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    loaded += n
                                    if (loaded > MAX_RESPONSE_BYTES) throw ResponseTooLargeException(MAX_RESPONSE_BYTES)
                                    out.write(buffer, 0, n)
                                    if (wantProgress && loaded - lastProgress >= PROGRESS_STEP_BYTES) {
                                        lastProgress = loaded
                                        resolveEvent(callId, progressPayload(), emitEvent)
                                    }
                                }
                            }
                            if (wantProgress) resolveEvent(callId, progressPayload(), emitEvent)
                            val bytes = out.toByteArray()
                            val text = if (isBinary) "" else GmHttpPolicy.decodeText(bytes, contentType)
                            val responseElement = if (responseType == "json") {
                                runCatching { json.parseToJsonElement(text) }.getOrNull()
                            } else {
                                null
                            }
                            resultPayload = buildString(text.length + 512) {
                                append("{\"status\":").append(resp.code)
                                append(",\"statusText\":").append(jsString(resp.message))
                                append(",\"finalUrl\":").append(jsString(resp.request.url.toString()))
                                append(",\"responseHeaders\":").append(jsString(headerText))
                                append(",\"responseText\":").append(jsString(text))
                                if (isBinary) {
                                    append(",\"responseBase64\":").append(jsString(Base64Codec.encode(bytes)))
                                    append(",\"responseMime\":").append(jsString(contentType))
                                } else if (responseType == "json") {
                                    if (responseElement != null) append(",\"response\":").append(responseElement.toString())
                                    else append(",\"response\":null")
                                }
                                append('}')
                            }
                            null
                        }
                        if (followUp == null) break
                        if (hop >= GmHttpPolicy.MAX_REDIRECTS) throw java.io.IOException("重定向次数过多")
                        currentRequest = if (!GmHttpPolicy.sameOrigin(currentRequest.url, followUp.url)) {
                            GmHttpPolicy.stripSensitiveHeaders(followUp)
                        } else {
                            followUp
                        }
                    }
                } finally {
                    synchronized(calls) { requestCalls.forEach(calls::remove) }
                    synchronized(pending) {
                        pending.remove(key)
                        if (finished.size >= MAX_FINISHED_KEYS) finished.remove(finished.first())
                        finished.add(key)
                    }
                }
                if (!cancelled.get()) {
                    resultPayload?.let { resolve(callId, it, rawEmit) }
                }
            } catch (t: Throwable) {
                val wasCancelled = cancelled.get() || closed
                if (!wasCancelled && !closed) {
                    B4Log.w("GmBridge", "GM_xmlhttpRequest 失败", t)
                    if (started.get()) {
                        val payload = errorPayload(t)
                        runCatching { resolve(callId, payload, emit) }
                            .onFailure { B4Log.w("GmBridge", "回传 GM_xhr 错误失败", it) }
                    } else {
                        // 连请求都没发出去（参数错误/关闭）：也回传错误，页面才能结束等待。
                        runCatching { resolve(callId, errorPayload(t), emit) }
                    }
                }
            }
        }
    }

    /** 取消进行中的 XHR；由 `abort()` 调用（脚本 id + callId 定位）。 */
    private fun abortXhr(scriptId: String, callId: String, abortId: String) {
        val key = if (abortId.isNotEmpty()) "$scriptId:$abortId" else "$scriptId:$callId"
        var entry: PendingXhr? = null
        var early = false
        synchronized(pending) {
            entry = pending.remove(key)
            // 只有「任务还没排到」才需要提前取消；已结束/已取消的请求重复 abort 是空操作。
            if (entry == null && !closed && !finished.contains(key)) {
                // 请求任务还没排到：记下来，任务启动时直接放弃，不再发出请求。
                if (earlyAborts.size >= MAX_EARLY_ABORTS) earlyAborts.remove(earlyAborts.first())
                earlyAborts.add(key)
                early = true
            }
        }
        val target = entry
        if (target != null) {
            synchronized(pending) {
                if (finished.size >= MAX_FINISHED_KEYS) finished.remove(finished.first())
                finished.add(key)
            }
            target.cancelled.set(true)
            synchronized(calls) { calls.remove(target.call) }
            // 先取消再回传：上面的 pending 移除保证只发一次 onabort。
            runCatching { target.call.cancel() }
        }
        if (early || target != null) {
            if (!closed) {
                runCatching {
                    resolveEvent(
                        abortId.ifEmpty { callId },
                        """{"error":"aborted","aborted":true,"readyState":4}""",
                        { js -> if (!closed && gmEnabled()) (target?.emit ?: emit)(js) }
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------ GM_download

    /**
     * 入队并开始跟踪一次 `GM_download`。
     *
     * 成功返回空串（事件随后经 [emit] 回传：onloadstart → onprogress* → onload/onerror）；
     * 校验/入队失败返回错误文案，并在有 callId 时同时把错误回传给页面（页面侧不会拿到异常）。
     * [callId] 为空表示旧的同步 dispatch 调用方式：只入队，不跟踪。
     */
    private fun startDownload(
        scriptId: String,
        callId: String,
        detailsJson: String,
        emit: (String) -> Unit,
        centerProvider: () -> DownloadCenter?
    ): String {
        val parsed = ScriptDownloadBridge.parse(detailsJson)
        if (parsed is ScriptDownloadBridge.ParseResult.Error) return failDownload(callId, emit, parsed.message)
        val request = (parsed as ScriptDownloadBridge.ParseResult.Ok).request
        val center = runCatching { centerProvider() }.getOrNull()
            ?: return failDownload(callId, emit, "下载服务未接入：当前版本无法保存文件")
        // 先记下入队前的任务 id：用于把「本次新建的任务」与同 URL 的旧完成记录区分开。
        val beforeIds = runCatching { center.tasks() }.getOrNull().orEmpty().mapTo(HashSet()) { it.id }
        val error = ScriptDownloadBridge.enqueue(request, center)
        if (error != null) return failDownload(callId, emit, error)
        if (callId.isEmpty()) return ""
        val entry = PendingDownload(
            scriptId = scriptId,
            callId = callId,
            url = request.url,
            beforeIds = beforeIds,
            emit = emit
        )
        synchronized(pendingDownloads) { pendingDownloads["$scriptId:$callId"] = entry }
        ensureDownloadPoller()
        if (!closed && gmEnabled()) {
            runCatching { resolveEvent(callId, DOWNLOAD_START_PAYLOAD, emit) }
        }
        return ""
    }

    /** 失败回传：有 callId 时走 onerror（经 __olfactGmResolve），同时返回错误文案给同步调用方。 */
    private fun failDownload(callId: String, emit: (String) -> Unit, message: String): String {
        if (callId.isNotEmpty() && !closed && gmEnabled()) {
            val payload = buildJsonObject { put("error", JsonPrimitive(message)) }.toString()
            runCatching { resolve(callId, payload, emit) }
        }
        return message
    }

    private fun ensureDownloadPoller() {
        synchronized(downloadPoller) {
            if (downloadPollerStarted || closed) return
            downloadPollerStarted = true
            downloadPoller.scheduleWithFixedDelay(
                {
                    runCatching { pollDownloads() }
                        .onFailure { B4Log.w("GmBridge", "GM_download 状态轮询失败", it) }
                },
                DOWNLOAD_POLL_MS, DOWNLOAD_POLL_MS, TimeUnit.MILLISECONDS
            )
        }
    }

    /**
     * 轮询所有进行中的 GM_download。
     *
     * 下载中心不提供任务 id 回传/完成回调，这里读取 [DownloadCenter.tasks] 的内存快照：
     * - 首次按 URL 找到本次任务（新 id 优先，其次队列去重到的同 URL 活动任务）；
     * - 字节/分段/状态变化时回传 onprogress；
     * - DONE → onload，FAILED → onerror，任务被移除 → onerror；
     * - 入队后长时间找不到任务（如外部下载器接管）→ onerror；
     * - 取消在任务还没出现时发生：等任务出现后补一次 remove，确保真的取消。
     */
    private fun pollDownloads() {
        if (closed) return
        val entries = synchronized(pendingDownloads) { pendingDownloads.entries.map { it.key to it.value } }
        if (entries.isEmpty()) return
        val center = downloadCenter?.let { runCatching { it() }.getOrNull() } ?: return
        val tasks = runCatching { center.tasks() }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        for ((key, entry) in entries) {
            if (closed) return
            runCatching { pollDownload(key, entry, center, tasks, now) }
                .onFailure { B4Log.w("GmBridge", "GM_download 状态处理失败", it) }
        }
    }

    private fun pollDownload(
        key: String,
        entry: PendingDownload,
        center: DownloadCenter,
        tasks: List<DownloadTask>,
        now: Long
    ) {
        val knownId = entry.taskId
        val task: DownloadTask? = if (knownId != null) {
            tasks.firstOrNull { it.id == knownId }
        } else {
            findDownloadTask(tasks, entry)?.also { entry.taskId = it.id }
        }
        if (entry.cancelled.get()) {
            // abort 早于任务出现：任务一旦出现就移除，保证取消真的落到下载队列上。
            val id = task?.id ?: knownId
            if (id != null) {
                synchronized(pendingDownloads) { pendingDownloads.remove(key) }
                runCatching { center.remove(id, false) }
            } else if (now - entry.startedAt >= DOWNLOAD_DISCOVERY_TIMEOUT_MS) {
                synchronized(pendingDownloads) { pendingDownloads.remove(key) }
            }
            return
        }
        if (task == null) {
            if (knownId != null) {
                // 已跟踪到任务后又从队列里消失：用户手动删了记录，或队列被清空。
                finishDownload(key, entry, errorJson("下载任务已从下载队列中移除"))
            } else if (now - entry.startedAt >= DOWNLOAD_DISCOVERY_TIMEOUT_MS) {
                finishDownload(key, entry, errorJson("下载任务未出现在下载队列中"))
            }
            return
        }
        when (task.state) {
            DownloadState.DONE -> finishDownload(key, entry, successJson(task))
            DownloadState.FAILED -> finishDownload(
                key,
                entry,
                errorJson(task.error?.takeIf { it.isNotBlank() } ?: "下载失败")
            )
            else -> {
                if (task.doneBytes != entry.lastLoaded || task.totalBytes != entry.lastTotal ||
                    task.state != entry.lastState
                ) {
                    entry.lastLoaded = task.doneBytes
                    entry.lastTotal = task.totalBytes
                    entry.lastState = task.state
                    if (!entry.cancelled.get()) {
                        runCatching { resolveEvent(entry.callId, progressPayload(task), entry.emit) }
                    }
                }
            }
        }
    }

    /** 同 URL 的任务：优先本次入队后新建的，其次队列去重到的同 URL 活动任务。 */
    private fun findDownloadTask(tasks: List<DownloadTask>, entry: PendingDownload): DownloadTask? {
        val sameUrl = tasks.filter { it.url == entry.url }
        return sameUrl.firstOrNull { it.id !in entry.beforeIds }
            ?: sameUrl.filter {
                it.state == DownloadState.QUEUED || it.state == DownloadState.RUNNING ||
                    it.state == DownloadState.PAUSED || it.state == DownloadState.MERGING
            }.maxByOrNull { it.createdAt }
    }

    private fun finishDownload(key: String, entry: PendingDownload, payloadJson: String) {
        val removed = synchronized(pendingDownloads) { pendingDownloads.remove(key) != null }
        if (!removed || closed) return
        runCatching { resolve(entry.callId, payloadJson, entry.emit) }
    }

    /** `abort()`：取消并移除已入队的下载，回传 onabort 事件。 */
    private fun abortDownload(scriptId: String, callId: String, abortId: String, emit: (String) -> Unit) {
        val key = if (abortId.isNotEmpty()) "$scriptId:$abortId" else "$scriptId:$callId"
        val entry = synchronized(pendingDownloads) { pendingDownloads[key] } ?: return
        if (!entry.cancelled.compareAndSet(false, true)) return
        val center = downloadCenter?.let { runCatching { it() }.getOrNull() }
        val taskId = entry.taskId
        if (center != null && taskId != null) {
            synchronized(pendingDownloads) { pendingDownloads.remove(key) }
            runCatching { center.remove(taskId, false) }
        }
        // 任务还没出现在队列里时先保留 entry，由轮询线程在它出现后移除（见 pollDownload）。
        if (!closed && gmEnabled()) {
            runCatching { resolveEvent(entry.callId, DOWNLOAD_ABORTED_PAYLOAD, emit) }
        }
    }

    private fun progressPayload(task: DownloadTask): String = buildString(192) {
        append("{\"readyState\":3")
        append(",\"loaded\":").append(task.doneBytes)
        append(",\"total\":").append(task.totalBytes)
        append(",\"lengthComputable\":").append(task.totalBytes > 0)
        append(",\"segmentsDone\":").append(task.segmentsDone)
        append(",\"segmentsTotal\":").append(task.segmentsTotal)
        append(",\"fileName\":").append(jsString(task.name))
        append('}')
    }

    private fun successJson(task: DownloadTask): String = buildString(160) {
        append("{\"fileName\":").append(jsString(task.name))
        append(",\"savePath\":").append(jsString(task.savePath))
        append(",\"url\":").append(jsString(task.url))
        append('}')
    }

    private fun errorJson(message: String): String =
        buildJsonObject { put("error", JsonPrimitive(message)) }.toString()

    /** 供测试/诊断用：当前还有多少个 GM_download 在跟踪。 */
    internal fun pendingDownloadCount(): Int = synchronized(pendingDownloads) { pendingDownloads.size }

    /** 事件（onloadstart/onprogress/onabort）回包：payload 交给页面侧按事件类型分发。 */
    private fun resolveEvent(callId: String, payloadJson: String, emit: (String) -> Unit) {
        emit("window.__olfactGmEvent&&window.__olfactGmEvent(${jsString(callId)},${jsString(payloadJson)});")
    }

    private fun errorPayload(t: Throwable): String = buildJsonObject {
        put("error", JsonPrimitive(t.message ?: t.javaClass.simpleName))
        if (isTimeout(t)) put("timeout", JsonPrimitive(true))
    }.toString()

    private fun isTimeout(t: Throwable): Boolean {
        var current: Throwable? = t
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            if (current is SocketTimeoutException || current is InterruptedIOException) return true
            current = current.cause
        }
        return false
    }

    private fun resolve(callId: String, payloadJson: String, emit: (String) -> Unit) {
        emit("window.__olfactGmResolve&&window.__olfactGmResolve(${jsString(callId)},${jsString(payloadJson)});")
    }

    /**
     * 供测试/诊断用：当前是否还有进行中的 XHR 或排队中的任务。
     * 纯内存查询，不会阻塞。
     */
    internal fun pendingCount(): Int = synchronized(pending) { pending.size }

    companion object {
        private const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024
        private const val PROGRESS_STEP_BYTES = 32L * 1024
        private const val MAX_EARLY_ABORTS = 64
        private const val MAX_FINISHED_KEYS = 128

        /** GM_download 轮询下载中心任务快照的间隔。 */
        private const val DOWNLOAD_POLL_MS = 200L

        /** 入队后多久还找不到对应任务就认为入队失败（如外部下载器接管）。 */
        private const val DOWNLOAD_DISCOVERY_TIMEOUT_MS = 30_000L

        private const val DOWNLOAD_START_PAYLOAD =
            """{"readyState":1,"loaded":0,"total":0,"lengthComputable":false}"""

        private const val DOWNLOAD_ABORTED_PAYLOAD = """{"aborted":true,"readyState":4}"""

        /** 常数时间比较 WebView capability；未配置 capability 的调用一律拒绝。 */
        fun capabilityMatches(expected: String, supplied: String): Boolean {
            if (expected.isEmpty()) return false
            return MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                supplied.toByteArray(Charsets.UTF_8)
            )
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(AppDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        /** JSON 字符串字面量（带引号 + 转义），用于拼 JS。 */
        fun jsString(text: String): String {
            val sb = StringBuilder(text.length + 16)
            sb.append('"')
            for (c in text) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\u2028' -> sb.append("\\u2028")
                    '\u2029' -> sb.append("\\u2029")
                    else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}

private fun JsonArray.stringArg(index: Int): String =
    (getOrNull(index) as? JsonPrimitive)?.contentOrNull ?: ""

private fun JsonArray.rawArg(index: Int): String? = getOrNull(index)?.toString()

/**
 * 在 document-start 运行的引导脚本：只锁定原生桥与回包通道，不暴露 capability。
 * 页面脚本先于用户脚本运行时，无法再替换这些属性来截获 GM 回包。
 */
private val BOOTSTRAP_JS = """
(function(){
  var nativeBridge = window.__olfactGmBridge || null;
  if (!nativeBridge || typeof nativeBridge.dispatch !== "function") return;
  function lock(name, value) {
    try {
      Object.defineProperty(window, name, {
        value: value, writable: false, configurable: false, enumerable: false
      });
    } catch (e) {}
  }
  lock("__olfactGmBridge", nativeBridge);
  lock("__olfactGmBridgeLocked", nativeBridge);
  var callbacks = {};
  var menus = {};
  lock("__olfactGmCallbacks", callbacks);
  lock("__olfactGmMenus", menus);
  function decodeBinary(cb, p) {
    if (!p || !p.responseBase64) return;
    try {
      var bin = atob(String(p.responseBase64));
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      var rt = String((cb && cb.responseType) || "").toLowerCase();
      if (rt === "blob") {
        try { p.response = new Blob([bytes], { type: String(p.responseMime || "") }); }
        catch (e) { p.response = bytes.buffer; }
      } else {
        p.response = bytes.buffer;
      }
    } catch (e) { p.response = null; }
    try { delete p.responseBase64; } catch (e) {}
  }
  lock("__olfactGmResolve", function(callId, payloadJson) {
    var cb = callbacks[callId];
    if (!cb) return;
    delete callbacks[callId];
    var p = {};
    try { p = JSON.parse(payloadJson); } catch (e) { p = {}; }
    decodeBinary(cb, p);
    try {
      if (p.aborted) {
        if (cb.onabort) cb.onabort(p);
      } else if (p.error) {
        if (p.timeout) {
          if (cb.ontimeout) cb.ontimeout(p);
          else if (cb.onerror) cb.onerror(p);
        } else if (cb.onerror) cb.onerror(p);
      } else if (cb.onload) cb.onload(p);
      if (cb.onloadend) cb.onloadend(p);
    } catch (e) {}
  });
  lock("__olfactGmEvent", function(callId, payloadJson) {
    var cb = callbacks[callId];
    if (!cb) return;
    var p = {};
    try { p = JSON.parse(payloadJson); } catch (e) { p = {}; }
    try {
      if (p.aborted) {
        delete callbacks[callId];
        if (cb.onabort) cb.onabort(p);
        if (cb.onloadend) cb.onloadend(p);
      } else if (p.readyState === 1) {
        if (cb.onloadstart) cb.onloadstart(p);
      } else if (p.readyState === 3) {
        if (cb.onprogress) cb.onprogress(p);
      }
    } catch (e) {}
  });
  lock("__olfactGmMenuInvoke", function(commandId) {
    var cb = menus[commandId];
    if (typeof cb !== "function") return false;
    try { cb(); return true; }
    catch (e) {
      try { if (window.console && console.error) console.error("[olfact] 菜单命令执行失败", e); } catch (x) {}
      return false;
    }
  });
})();
""".trimIndent()

/**
 * 页面侧前置代码。**故意不闭合 IIFE**：脚本体要能看见 GM_* 这些局部变量，
 * 由 [GmBridge.wrap] 在末尾补 `})();`。
 *
 * capability 只嵌在这个闭包里并作为每次原生调用的第一个参数；这里不创建任何
 * window.__olfactGmBridge 别名，也不覆盖页面的 window.GM_*。页面侧只使用闭包内的
 * `GM_legacy`（旧同步/回调 API）与 `GM`（Promise API）。
 */
private const val PRELUDE_BODY = """
var __id = %SCRIPT_ID%;
var __meta = %SCRIPT_META%;
var __cap = %CAPABILITY%;
var __bridge = window.__olfactGmBridgeLocked || window.__olfactGmBridge || null;
var __callSeq = 0;
function __randomNonce() {
  try {
    if (window.crypto && window.crypto.getRandomValues) {
      var a = new Uint32Array(2);
      window.crypto.getRandomValues(a);
      return a[0].toString(36) + a[1].toString(36);
    }
  } catch (e) {}
  return Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2);
}
var __docNonce = __randomNonce();
window.__olfactGmCallbacks = window.__olfactGmCallbacks || {};
window.__olfactGmMenus = window.__olfactGmMenus || {};
if (!window.__olfactGmMenuInvoke) {
  // 脚本页/浏览器菜单执行命令时注入的入口：回调保存在注册它的文档里。
  window.__olfactGmMenuInvoke = function(commandId) {
    var cb = window.__olfactGmMenus[commandId];
    if (typeof cb !== "function") return false;
    try { cb(); return true; }
    catch (e) {
      try { if (window.console && console.error) console.error("[olfact] 菜单命令执行失败", e); } catch (x) {}
      return false;
    }
  };
}
if (!window.__olfactGmResolve) {
  window.__olfactGmResolve = function(callId, payloadJson) {
    var cb = window.__olfactGmCallbacks[callId];
    if (!cb) return;
    delete window.__olfactGmCallbacks[callId];
    var p = {};
    try { p = JSON.parse(payloadJson); } catch (e) { p = {}; }
    __gmDecodeBinary(cb, p);
    try {
      if (p.aborted) {
        if (cb.onabort) cb.onabort(p);
      } else if (p.error) {
        if (p.timeout) {
          if (cb.ontimeout) cb.ontimeout(p);
          else if (cb.onerror) cb.onerror(p);
        } else if (cb.onerror) cb.onerror(p);
      } else {
        if (cb.onload) cb.onload(p);
      }
      if (cb.onloadend) cb.onloadend(p);
    } catch (e) {}
  };
}
function __gmDecodeBinary(cb, p) {
  if (!p || !p.responseBase64) return;
  try {
    var bin = atob(String(p.responseBase64));
    var bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    var rt = String((cb && cb.responseType) || "").toLowerCase();
    if (rt === "blob") {
      try { p.response = new Blob([bytes], { type: String(p.responseMime || "") }); }
      catch (e) { p.response = bytes.buffer; }
    } else {
      p.response = bytes.buffer;
    }
  } catch (e) {
    p.response = null;
  }
  try { delete p.responseBase64; } catch (e) {}
}
if (!window.__olfactGmEvent) {
  // XHR 中间事件（onloadstart / onprogress / onabort）：回包不改回调表；
  // abort 是终止事件，触发 onabort + onloadend 后移除回调，后续事件一律丢弃。
  window.__olfactGmEvent = function(callId, payloadJson) {
    var cb = window.__olfactGmCallbacks[callId];
    if (!cb) return;
    var p = {};
    try { p = JSON.parse(payloadJson); } catch (e) { p = {}; }
    try {
      if (p.aborted) {
        delete window.__olfactGmCallbacks[callId];
        if (cb.onabort) cb.onabort(p);
        if (cb.onloadend) cb.onloadend(p);
      } else if (p.readyState === 1) {
        if (cb.onloadstart) cb.onloadstart(p);
      } else if (p.readyState === 3) {
        if (cb.onprogress) cb.onprogress(p);
      }
    } catch (e) {}
  };
}
function __call(method, args) {
  if (!__bridge || !__bridge.dispatch) return null;
  try { return String(__bridge.dispatch(__cap, __id, "", method, JSON.stringify(args || []))); }
  catch (e) { return null; }
}
function __async(method, args, cb) {
  if (!__bridge || !__bridge.dispatch) {
    if (cb && cb.onerror) cb.onerror({ error: "GM bridge unavailable" });
    if (cb && cb.onloadend) cb.onloadend({ error: "GM bridge unavailable" });
    return null;
  }
  var callId = __id + ":" + __docNonce + ":" + (++__callSeq);
  window.__olfactGmCallbacks[callId] = cb || {};
  try { __bridge.dispatch(__cap, __id, callId, method, JSON.stringify(args || [])); }
  catch (e) {
    delete window.__olfactGmCallbacks[callId];
    if (cb && cb.onerror) cb.onerror({ error: String(e) });
    if (cb && cb.onloadend) cb.onloadend({ error: String(e) });
    return null;
  }
  return callId;
}
var GM_info = { script: __meta, scriptHandler: "olfact", version: "0.1" };
function __gmUnavailable(name) {
  try {
    if (window.console && console.warn) {
      console.warn("[olfact] " + name + " 需要 GM 原生桥，但当前页面没有可用的桥（未挂载或已关闭）：这次调用不会保存/读取任何值。");
    }
  } catch (e) {}
}
var GM_getValue = function(key, def) {
  // 没有原生桥时返回 undefined（而不是调用方给的默认值）：否则脚本无法区分
  // 「真的没存过值」和「GM 存储根本不可用」，只会以为自己的写入丢了。
  if (!__bridge) return undefined;
  var raw = __call("get", [String(key)]);
  // 原生侧用独立哨兵表示「键不存在」。别把字符串 "null" 当缺失：
  // GM_setValue("k", null) 存的就是 JSON 文本 "null"，必须原样返回 null。
  if (raw === null || raw === undefined || raw === "__OLFACT_GM_VALUE_MISSING__") return def;
  try { return JSON.parse(raw); } catch (e) { return def; }
};
var GM_setValue = function(key, value) {
  if (!__bridge) { __gmUnavailable("GM_setValue"); return; }
  __call("set", [String(key), value === undefined ? null : value]);
};
var GM_deleteValue = function(key) {
  if (!__bridge) { __gmUnavailable("GM_deleteValue"); return; }
  __call("delete", [String(key)]);
};
var GM_listValues = function() {
  if (!__bridge) return [];
  var raw = __call("keys", []);
  try { return JSON.parse(raw) || []; } catch (e) { return []; }
};
var GM_log = function() {
  var parts = [];
  for (var i = 0; i < arguments.length; i++) parts.push(String(arguments[i]));
  __call("log", [parts.join(" ")]);
  if (window.console && console.log) { try { console.log.apply(console, arguments); } catch (e) {} }
};
var GM_addStyle = function(css) {
  var s = document.createElement("style");
  s.textContent = String(css);
  (document.head || document.documentElement).appendChild(s);
  return s;
};
var GM_addElement = function(parentOrTag, tagOrAttrs, maybeAttrs) {
  var parent = document.head || document.documentElement;
  var tag = parentOrTag;
  var attrs = tagOrAttrs;
  if (parentOrTag && typeof parentOrTag !== "string" && parentOrTag.appendChild) {
    parent = parentOrTag;
    tag = tagOrAttrs;
    attrs = maybeAttrs;
  }
  var el = document.createElement(String(tag));
  if (attrs && typeof attrs === "object") {
    for (var k in attrs) {
      if (!Object.prototype.hasOwnProperty.call(attrs, k)) continue;
      var v = attrs[k];
      if (k === "textContent") el.textContent = v == null ? "" : String(v);
      else if (v !== undefined && v !== null) el.setAttribute(k, String(v));
    }
  }
  if (parent) parent.appendChild(el);
  return el;
};
var GM_xmlhttpRequest = function(details) {
  var d = details || {};
  // 回调函数不能被 JSON.stringify 序列化；用内部布尔标记告诉原生侧是否发送中间事件。
  var wire = {};
  for (var k in d) {
    if (Object.prototype.hasOwnProperty.call(d, k)) wire[k] = d[k];
  }
  wire.__olfactStart = typeof d.onloadstart === "function";
  wire.__olfactProgress = typeof d.onprogress === "function";
  var callId = __async("xhr", [wire], d);
  var handle = { abort: function() {} };
  if (callId) {
    handle.abort = function() {
      // 回调已结束（onload/onerror/onabort 已触发）后再 abort 是空操作。
      if (!window.__olfactGmCallbacks[callId]) return;
      __call("xhrAbort", [callId]);
    };
  }
  return handle;
};
var GM_download = function(details, onload, onerror) {
  var d = details;
  if (typeof d === "string") d = { url: d };
  if (!d) d = {};
  var done = false;
  var failSync = function(message) {
    try {
      if (window.console && console.warn) console.warn("[olfact] GM_download 失败: " + message);
    } catch (e) {}
    var payload = { error: String(message) };
    try { if (typeof onerror === "function") onerror(payload); } catch (e) {}
    try { if (typeof d.onerror === "function") d.onerror(payload); } catch (e) {}
    try { if (typeof d.onloadend === "function") d.onloadend(payload); } catch (e) {}
  };
  if (!d.url) { failSync("缺少 url"); return null; }
  var request = {
    url: String(d.url),
    name: d.name ? String(d.name) : null,
    pageUrl: String(location.href || ""),
    referer: d.referer ? String(d.referer) : "",
    headers: d.headers || null
  };
  // 异步回包：onloadstart / onprogress 走 __olfactGmEvent，最终结果走 __olfactGmResolve。
  var cb = {
    onloadstart: function(p) {
      try { if (typeof d.onloadstart === "function") d.onloadstart(p); } catch (e) {}
    },
    onprogress: function(p) {
      try { if (typeof d.onprogress === "function") d.onprogress(p); } catch (e) {}
    },
    onload: function(p) {
      done = true;
      try { if (typeof onload === "function") onload(p); } catch (e) {}
      try { if (typeof d.onload === "function") d.onload(p); } catch (e) {}
    },
    onerror: function(p) {
      done = true;
      try { if (typeof onerror === "function") onerror(p); } catch (e) {}
      try { if (typeof d.onerror === "function") d.onerror(p); } catch (e) {}
    },
    onabort: function(p) {
      done = true;
      try { if (typeof d.onabort === "function") d.onabort(p); } catch (e) {}
    },
    onloadend: function(p) {
      try { if (typeof d.onloadend === "function") d.onloadend(p); } catch (e) {}
    }
  };
  var callId = __async("download", [request], cb);
  if (!callId) return { abort: function() {} };
  return {
    abort: function() {
      // 回调已结束（onload/onerror/onabort 已触发）后再 abort 是空操作。
      if (done) return;
      if (!window.__olfactGmCallbacks[callId]) return;
      done = true;
      __call("downloadAbort", [callId]);
    }
  };
};
var GM_openInTab = function(url, options) {
  var target = String(url);
  var raw = __call("openTab", [target]);
  var http = /^https?:\/\//i.test(target);
  if (raw === null || raw === undefined) {
    if (http) { try { window.open(target, "_blank"); } catch (e) {} }
    return { closed: false, close: function() {} };
  }
  var error = String(raw);
  if (error !== "") {
    try { if (window.console && console.warn) console.warn("[olfact] GM_openInTab 失败: " + error); } catch (e) {}
    // 原生开标签钩子尚未接线时退回 window.open；协议不合法（非 http/https）不尝试。
    if (http && error.indexOf("未接入") >= 0) {
      try { window.open(target, "_blank"); } catch (e) {}
      return { closed: false, close: function() {} };
    }
    return { closed: true, close: function() {}, error: error };
  }
  return { closed: false, close: function() {} };
};
var GM_setClipboard = function(text, info) {
  var value = String(text);
  var raw = __call("clipboard", [value]);
  if (raw !== null) return;
  try {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      var pending = navigator.clipboard.writeText(value);
      if (pending && pending.catch) pending.catch(function() {});
    }
  } catch (e) {}
};
var GM_registerMenuCommand = function(caption, onClick) {
  var id = __call("menuRegister", [
    String(caption === null || caption === undefined ? "" : caption),
    String(location.href || ""),
    String(__meta.name || "")
  ]);
  if (id === null || id === undefined || id === "") return "";
  window.__olfactGmMenus[id] = onClick;
  return id;
};
var GM_unregisterMenuCommand = function(commandId) {
  if (commandId === null || commandId === undefined) return;
  delete window.__olfactGmMenus[String(commandId)];
  __call("menuUnregister", [String(commandId)]);
};
function __resourceEntry(name) {
  var list = __meta.resources || [];
  var key = String(name);
  for (var i = 0; i < list.length; i++) {
    if (!list[i]) continue;
    if (String(list[i].name) === key || String(list[i].url) === key) return list[i];
  }
  return null;
}
var GM_getResourceText = function(name) {
  var entry = __resourceEntry(name);
  if (!entry) return null;
  var raw = __call("resourceText", [String(entry.url)]);
  if (raw === null || raw === undefined || raw === "") return null;
  try { return JSON.parse(raw); } catch (e) { return null; }
};
var GM_getResourceURL = function(name) {
  var entry = __resourceEntry(name);
  if (!entry) return null;
  var raw = __call("resourceUrl", [String(entry.url)]);
  if (raw === null || raw === undefined || raw === "") return null;
  try { return JSON.parse(raw); } catch (e) { return null; }
};
var GM_notification = function(details, ondone) {
  if (typeof details === "string") details = { text: details };
  if (!details) return;
  var title = String(details.title || "脚本");
  var text = String(details.text || details.message || "");
  var raw = __call("notification", [title, text]);
  if (raw !== null) {
    try {
      if (typeof ondone === "function") ondone();
      if (details.ondone) details.ondone();
    } catch (e) {}
    return;
  }
  try {
    if (window.Notification && text) {
      var n = new Notification(title, { body: text });
      if (typeof ondone === "function") n.onclose = ondone;
      else if (details.ondone) n.onclose = details.ondone;
    }
  } catch (e) {}
};
var unsafeWindow = window;
var GM_legacy = {
  GM_info: GM_info,
  GM_getValue: GM_getValue,
  GM_setValue: GM_setValue,
  GM_deleteValue: GM_deleteValue,
  GM_listValues: GM_listValues,
  GM_log: GM_log,
  GM_addStyle: GM_addStyle,
  GM_addElement: GM_addElement,
  GM_xmlhttpRequest: GM_xmlhttpRequest,
  GM_openInTab: GM_openInTab,
  GM_setClipboard: GM_setClipboard,
  GM_download: GM_download,
  GM_registerMenuCommand: GM_registerMenuCommand,
  GM_unregisterMenuCommand: GM_unregisterMenuCommand,
  GM_getResourceText: GM_getResourceText,
  GM_getResourceURL: GM_getResourceURL,
  GM_notification: GM_notification,
  info: GM_info,
  getValue: GM_getValue,
  setValue: GM_setValue,
  deleteValue: GM_deleteValue,
  listValues: GM_listValues,
  log: GM_log,
  addStyle: GM_addStyle,
  addElement: GM_addElement,
  xmlHttpRequest: GM_xmlhttpRequest,
  openInTab: GM_openInTab,
  setClipboard: GM_setClipboard,
  download: GM_download,
  registerMenuCommand: GM_registerMenuCommand,
  unregisterMenuCommand: GM_unregisterMenuCommand,
  getResourceText: GM_getResourceText,
  getResourceUrl: GM_getResourceURL,
  notification: GM_notification,
  unsafeWindow: unsafeWindow
};
var GM = {};
GM.info = GM_info;
GM.getValue = function(key, def) {
  try { return Promise.resolve(GM_getValue(key, def)); } catch (e) { return Promise.reject(e); }
};
GM.setValue = function(key, value) {
  try { return Promise.resolve(GM_setValue(key, value)); } catch (e) { return Promise.reject(e); }
};
GM.deleteValue = function(key) {
  try { return Promise.resolve(GM_deleteValue(key)); } catch (e) { return Promise.reject(e); }
};
GM.listValues = function() {
  try { return Promise.resolve(GM_listValues()); } catch (e) { return Promise.reject(e); }
};
GM.addStyle = function(css) {
  try { return Promise.resolve(GM_addStyle(css)); } catch (e) { return Promise.reject(e); }
};
GM.addElement = function() {
  try { return Promise.resolve(GM_addElement.apply(null, arguments)); } catch (e) { return Promise.reject(e); }
};
GM.xmlHttpRequest = function(details) {
  var handle = { abort: function() {} };
  var promise = new Promise(function(resolve, reject) {
    var d = {};
    var original = details || {};
    for (var k in original) {
      if (Object.prototype.hasOwnProperty.call(original, k)) d[k] = original[k];
    }
    var onload = d.onload, onerror = d.onerror, ontimeout = d.ontimeout, onabort = d.onabort;
    d.onload = function(r) {
      try { if (typeof onload === "function") onload(r); resolve(r); }
      catch (e) { reject(e); }
    };
    d.onerror = function(r) {
      try { if (typeof onerror === "function") onerror(r); } catch (e) {}
      reject(r);
    };
    d.ontimeout = function(r) {
      try { if (typeof ontimeout === "function") ontimeout(r); } catch (e) {}
      reject(r);
    };
    d.onabort = function(r) {
      try { if (typeof onabort === "function") onabort(r); } catch (e) {}
      reject(r);
    };
    try { handle = GM_xmlhttpRequest(d); } catch (e) { reject(e); }
  });
  try { promise.abort = function() { handle.abort(); }; } catch (e) {}
  return promise;
};
GM.setClipboard = function(text, info) {
  try { return Promise.resolve(GM_setClipboard(text, info)); } catch (e) { return Promise.reject(e); }
};
GM.notification = function(details, ondone) {
  try { return Promise.resolve(GM_notification(details, ondone)); } catch (e) { return Promise.reject(e); }
};
GM.download = function(details) {
  var handle = { abort: function() {} };
  var promise = new Promise(function(resolve, reject) {
    var original = details;
    var d = typeof details === "string" ? { url: details } : {};
    if (original && typeof original === "object") {
      for (var k in original) {
        if (Object.prototype.hasOwnProperty.call(original, k)) d[k] = original[k];
      }
    }
    var onload = d.onload, onerror = d.onerror, onabort = d.onabort;
    d.onload = function(r) {
      try { if (typeof onload === "function") onload(r); resolve(r); } catch (e) { reject(e); }
    };
    d.onerror = function(r) {
      try { if (typeof onerror === "function") onerror(r); } catch (e) {}
      reject(r);
    };
    d.onabort = function(r) {
      try { if (typeof onabort === "function") onabort(r); } catch (e) {}
      reject(r);
    };
    try { handle = GM_download(d) || handle; } catch (e) { reject(e); }
  });
  try { promise.abort = function() { handle.abort(); }; } catch (e) {}
  return promise;
};
GM.unregisterMenuCommand = function(commandId) {
  try { GM_unregisterMenuCommand(commandId); return Promise.resolve(); } catch (e) { return Promise.reject(e); }
};
GM.getResourceText = function(name) {
  try { return Promise.resolve(GM_getResourceText(name)); } catch (e) { return Promise.reject(e); }
};
GM.getResourceUrl = function(name) {
  try { return Promise.resolve(GM_getResourceURL(name)); } catch (e) { return Promise.reject(e); }
};
"""
