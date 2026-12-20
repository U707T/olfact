package cn.olfact.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import cn.olfact.app.BuildConfig
import cn.olfact.core.home.UpdateCheck
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 「检查更新」网络层：读 GitHub Release API，比较 versionName。
 *
 * 为什么不用 OkHttp：app 模块没有直接暴露 OkHttp 依赖（它在 core 里是 implementation，
 * 不传递），为了一个 GET 请求改 build.gradle 不划算；`HttpURLConnection` 在 API 24 上足够，
 * 且这条请求只在关于页/启动静默检查时发，量级很小。
 *
 * 线程模型：检查一律在后台单线程执行，回调切回主线程（关于页要弹窗、启动提示要 Toast）。
 */
object UpdateChecker {

    /** 检查结果。 */
    sealed class Result {
        /** 有更新。[notes] 可能为 null（Release 没写正文）。 */
        data class Found(
            val current: String,
            val latest: UpdateCheck.Release
        ) : Result()

        /** 已是最新。 */
        data class UpToDate(val current: String) : Result()

        /** 检查失败（网络/限流/响应异常），[message] 可直接给用户看。 */
        data class Failed(val message: String) : Result()
    }

    private const val DEFAULT_URL = UpdateCheck.DEFAULT_URL

    /** 后台只用一个线程：同一时间只允许一次检查，避免连点「检查更新」叠请求。 */
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "olfact-update-check").apply { isDaemon = true }
    }

    private val main = Handler(Looper.getMainLooper())

    val currentVersion: String
        get() = BuildConfig.VERSION_NAME

    /** 手动检查：结果回调到主线程。 */
    fun check(context: Context, onResult: (Result) -> Unit) {
        val app = context.applicationContext
        val url = AppSettings.get(HomeK.UPDATE_URL).trim().ifEmpty { DEFAULT_URL }
        executor.execute {
            val result = runCatching { runCheck(url) }
                .getOrElse { e ->
                    AppLog.w("update", "检查更新失败：${e.message ?: e.javaClass.simpleName}")
                    Result.Failed(friendlyError(e))
                }
            AppSettings.set(HomeK.UPDATE_CHECK_AT, System.currentTimeMillis())
            main.post { onResult(result) }
        }
    }

    /**
     * 启动时的静默检查（`about.auto_update` 开启且距上次检查超过 22 小时才查）。
     *
     * 失败静默（只写日志）；发现新版本时对同一版本只提示一次，避免每次冷启动都 Toast。
     */
    fun silentCheckOnStartup(context: Context) {
        val app = context.applicationContext
        if (!AppSettings.get(HomeK.AUTO_UPDATE)) return
        val now = System.currentTimeMillis()
        if (!UpdateCheck.shouldAutoCheck(AppSettings.get(HomeK.UPDATE_CHECK_AT), now)) return
        check(app) { result ->
            if (result is Result.Found) {
                val notified = AppSettings.get(HomeK.UPDATE_NOTIFIED)
                if (notified != result.latest.version) {
                    AppSettings.set(HomeK.UPDATE_NOTIFIED, result.latest.version)
                    runCatching {
                        android.widget.Toast.makeText(
                            app,
                            "发现新版本 ${result.latest.version}，可在「设置 → 关于与帮助」查看",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                    AppLog.i("update", "自动检查到新版本 ${result.latest.version}（当前 ${result.current}）")
                }
            }
        }
    }

    /** 真正发请求；抛异常表示网络层失败，由上层折成 [Result.Failed]。 */
    private fun runCheck(url: String): Result {
        val current = currentVersion
        var response = get(url)
        // GitHub 的 /releases/latest 只返回正式版；本项目每个版本都带 -rc 且标为 prerelease，
        // 该端点会一直 404。遇到 404 时退回列表接口，按版本号取最高的一个（跳过草稿）。
        if (response.code == HttpURLConnection.HTTP_NOT_FOUND) {
            val listUrl = UpdateCheck.releaseListUrl(url)
            if (listUrl != null) {
                response = get(listUrl)
                if (response.code in 200..299) {
                    val release = UpdateCheck.parseReleaseList(response.body)
                        ?: return Result.Failed("更新源没有可用的发布版本")
                    return verdict(current, release)
                }
            } else {
                return Result.Failed("更新源没有发布版本（404），请检查更新地址或稍后再试")
            }
        }
        if (response.code == HttpURLConnection.HTTP_NOT_FOUND) {
            return Result.Failed("更新源没有发布版本（404），请检查更新地址或稍后再试")
        }
        if (response.code == 403 || response.code == 429) {
            return Result.Failed("更新检查被限流（HTTP ${response.code}），请稍后再试")
        }
        if (response.code !in 200..299) {
            return Result.Failed("更新检查失败（HTTP ${response.code}）")
        }
        val release = UpdateCheck.parseLatest(response.body)
            ?: return Result.Failed("更新源返回的内容不是有效的 Release 信息")
        return verdict(current, release)
    }

    private data class Response(val code: Int, val body: String)

    private fun get(url: String): Response {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            // GitHub API 强制要求 User-Agent；固定版本串也方便对方识别流量来源。
            setRequestProperty("User-Agent", "olfact-android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            val code = connection.responseCode
            val body = if (code in 200..299) {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                ""
            }
            return Response(code, body)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun verdict(current: String, release: UpdateCheck.Release): Result =
        if (UpdateCheck.isNewer(current, release.version)) {
            Result.Found(current, release)
        } else {
            Result.UpToDate(current)
        }

    private fun friendlyError(error: Throwable): String = when (error) {
        is java.net.UnknownHostException -> "无法解析更新地址，请检查网络"
        is java.net.SocketTimeoutException -> "连接更新服务超时，请稍后再试"
        is java.io.IOException -> "网络异常：${error.message ?: "请稍后再试"}"
        else -> "检查更新失败：${error.message ?: error.javaClass.simpleName}"
    }
}
