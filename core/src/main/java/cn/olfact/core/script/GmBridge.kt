package cn.olfact.core.script

import cn.olfact.core.b4.B4Log
import cn.olfact.core.net.AppDns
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
import java.util.concurrent.TimeUnit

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

    /**
     * `GM_download` 入队回调：入参是页面传来的 details JSON，返回 null 表示已入队，
     * 否则返回给 onerror 的错误文案。由 ScriptSourceImpl 在装配时接到下载中心上。
     */
    @Volatile
    var downloadHandler: ((String) -> String?)? = null

    /** `GM_getResourceText`：按 `@resource` URL 读缓存文本；null = 未缓存/不可用。 */
    @Volatile
    var resourceText: ((String) -> String?)? = null

    /** `GM_getResourceURL`：按 `@resource` URL 生成 data URL；null = 未缓存/不可用。 */
    @Volatile
    var resourceDataUrl: ((String) -> String?)? = null

    fun shutdown() {
        synchronized(calls) {
            closed = true
            calls.forEach { it.cancel() }
        }
        executor.shutdownNow()
    }

    // ------------------------------------------------------------- 注入代码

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
        return buildString(body.length + 64) {
            append("(function(){\n")
            if (script.noFrames) append("if (window.top !== window) return;\n")
            append(body)
        }
    }

    /** prelude（未闭合的 IIFE）+ 脚本体 + 收尾。 */
    fun wrap(script: UserScript, body: String, capability: String = ""): String {
        if (!gmEnabled()) {
            // 关掉 GM 桥时仍执行脚本体，只是不暴露 GM_* 全局。
            return buildString(body.length + 128) {
                append("(function(){\n")
                if (script.noFrames) append("if (window.top !== window) return;\n")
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
        emit: ((String) -> Unit)? = null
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
                startXhr(callId, args.rawArg(0) ?: "{}", emit ?: this.emit)
                ""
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
                val handler = downloadHandler
                if (handler == null) {
                    "下载服务未接入：当前版本无法保存文件"
                } else {
                    // null = 已入队；非空 = 给页面 onerror 的错误文案。
                    handler(args.rawArg(0) ?: "{}") ?: ""
                }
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

    private fun startXhr(callId: String, detailsJson: String, emit: (String) -> Unit) {
        executor.execute {
            val payload = try {
                executeXhr(detailsJson)
            } catch (t: Throwable) {
                B4Log.w("GmBridge", "GM_xmlhttpRequest 失败", t)
                errorPayload(t)
            }
            if (!closed && gmEnabled()) runCatching { resolve(callId, payload, emit) }
                .onFailure { B4Log.w("GmBridge", "回传 GM_xhr 结果失败", it) }
        }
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

    private fun executeXhr(detailsJson: String): String {
        val d = runCatching { json.parseToJsonElement(detailsJson).jsonObject }.getOrNull()
            ?: throw IllegalArgumentException("details 不是对象")
        val url = d["url"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("缺少 url")
        val method = (d["method"]?.jsonPrimitive?.contentOrNull ?: "GET").uppercase()
        val dataElement = d["data"]
        val data = when (dataElement) {
            null, JsonNull -> null
            is JsonPrimitive -> if (dataElement.isString) dataElement.content else dataElement.toString()
            else -> dataElement.toString()
        }
        val headers = d["headers"] as? JsonObject
        val explicitContentType = headers?.entries
            ?.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value as? JsonPrimitive
        val explicitCookie = headers?.keys?.any { it.equals("Cookie", ignoreCase = true) } == true
        val anonymous = d["anonymous"]?.jsonPrimitive?.booleanOrNull == true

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

        val timeout = d["timeout"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        val client = if (timeout != null && timeout > 0) {
            http.newBuilder().callTimeout(timeout, TimeUnit.MILLISECONDS).build()
        } else {
            http
        }

        val call = client.newCall(builder.build())
        synchronized(calls) {
            check(!closed) { "GM bridge closed" }
            calls.add(call)
        }
        try {
            return call.execute().use { resp ->
                val text = resp.body.requireAtMost(MAX_RESPONSE_BYTES).string()
                val headerText = resp.headers.joinToString("\n") { "${it.first}: ${it.second}" }
                val responseElement = if (d["responseType"]?.jsonPrimitive?.contentOrNull.equals("json", ignoreCase = true)) {
                    runCatching { json.parseToJsonElement(text) }.getOrNull()
                } else {
                    null
                }
                buildString(text.length + 256) {
                    append("{\"status\":").append(resp.code)
                    append(",\"statusText\":").append(jsString(resp.message))
                    append(",\"finalUrl\":").append(jsString(resp.request.url.toString()))
                    append(",\"responseHeaders\":").append(jsString(headerText))
                    append(",\"responseText\":").append(jsString(text))
                    if (responseElement != null) append(",\"response\":").append(responseElement.toString())
                    else if (d["responseType"]?.jsonPrimitive?.contentOrNull.equals("json", ignoreCase = true)) {
                        append(",\"response\":null")
                    }
                    append('}')
                }
            }
        } finally {
            synchronized(calls) { calls.remove(call) }
        }
    }

    private fun resolve(callId: String, payloadJson: String, emit: (String) -> Unit) {
        emit("window.__olfactGmResolve&&window.__olfactGmResolve(${jsString(callId)},${jsString(payloadJson)});")
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024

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
var __bridge = window.__olfactGmBridge || null;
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
    try {
      if (p.error) {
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
function __call(method, args) {
  if (!__bridge || !__bridge.dispatch) return null;
  try { return String(__bridge.dispatch(__cap, __id, "", method, JSON.stringify(args || []))); }
  catch (e) { return null; }
}
function __async(method, args, cb) {
  if (!__bridge || !__bridge.dispatch) { if (cb && cb.onerror) cb.onerror({ error: "GM bridge unavailable" }); return; }
  var callId = __id + ":" + __docNonce + ":" + (++__callSeq);
  window.__olfactGmCallbacks[callId] = cb || {};
  try { __bridge.dispatch(__cap, __id, callId, method, JSON.stringify(args || [])); }
  catch (e) { delete window.__olfactGmCallbacks[callId]; if (cb && cb.onerror) cb.onerror({ error: String(e) }); }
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
  if (raw === null || raw === undefined || raw === "null") return def;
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
var GM_xmlhttpRequest = function(details) { __async("xhr", [details], details); };
var GM_download = function(details, onload, onerror) {
  var d = details;
  if (typeof d === "string") d = { url: d };
  var fail = function(message) {
    try {
      if (window.console && console.warn) console.warn("[olfact] GM_download 失败: " + message);
    } catch (e) {}
    var payload = { error: String(message) };
    try { if (typeof onerror === "function") onerror(payload); } catch (e) {}
    try { if (d && typeof d.onerror === "function") d.onerror(payload); } catch (e) {}
  };
  if (!d || !d.url) { fail("缺少 url"); return null; }
  var request = {
    url: String(d.url),
    name: d.name ? String(d.name) : null,
    pageUrl: String(location.href || ""),
    referer: d.referer ? String(d.referer) : "",
    headers: d.headers || null
  };
  var raw = __call("download", [request]);
  var error = (raw === null || raw === undefined) ? "下载桥不可用" : String(raw);
  if (error !== "") { fail(error); return null; }
  var done = function() {
    try { if (typeof onload === "function") onload({}); } catch (e) {}
    try { if (d && typeof d.onload === "function") d.onload({}); } catch (e) {}
  };
  done();
  // 下载中心没有取消接口：返回一个空壳 handle，避免脚本调用 abort() 直接报错。
  return { abort: function() {} };
};
var GM_openInTab = function(url) { window.open(String(url), "_blank"); };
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
  return new Promise(function(resolve, reject) {
    var d = {};
    var original = details || {};
    for (var k in original) {
      if (Object.prototype.hasOwnProperty.call(original, k)) d[k] = original[k];
    }
    var onload = d.onload, onerror = d.onerror, ontimeout = d.ontimeout;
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
    try { GM_xmlhttpRequest(d); } catch (e) { reject(e); }
  });
};
GM.setClipboard = function(text, info) {
  try { return Promise.resolve(GM_setClipboard(text, info)); } catch (e) { return Promise.reject(e); }
};
GM.notification = function(details, ondone) {
  try { return Promise.resolve(GM_notification(details, ondone)); } catch (e) { return Promise.reject(e); }
};
GM.download = function(details) {
  return new Promise(function(resolve, reject) {
    var original = details;
    var d = typeof details === "string" ? { url: details } : {};
    if (original && typeof original === "object") {
      for (var k in original) {
        if (Object.prototype.hasOwnProperty.call(original, k)) d[k] = original[k];
      }
    }
    var onload = d.onload, onerror = d.onerror;
    d.onload = function(r) {
      try { if (typeof onload === "function") onload(r); resolve(r); } catch (e) { reject(e); }
    };
    d.onerror = function(r) {
      try { if (typeof onerror === "function") onerror(r); } catch (e) {}
      reject(r);
    };
    try { GM_download(d); } catch (e) { reject(e); }
  });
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
