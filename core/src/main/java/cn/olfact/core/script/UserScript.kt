package cn.olfact.core.script

import kotlinx.serialization.Serializable

/**
 * `@resource` 声明的资源。
 *
 * 与 `@require` 的区别：require 是「脚本依赖的 JS，注入前必须执行」，resource 是
 * 「脚本自带的数据文件」，只在脚本调用 `GM_getResourceText` / `GM_getResourceURL` 时按需取用。
 * 两者都由 [ScriptDependencyStore] 下载并缓存。
 */
@Serializable
data class ScriptResource(
    /** 脚本里 `GM_getResourceText("name")` 用的名字；缺省时取 URL 文件名。 */
    val name: String,
    val url: String
)

@Serializable
enum class RunAt {
    DOCUMENT_START,
    DOCUMENT_END,
    DOCUMENT_IDLE,
    BODY_END;

    val metaName: String
        get() = when (this) {
            DOCUMENT_START -> "document-start"
            DOCUMENT_END -> "document-end"
            DOCUMENT_IDLE -> "document-idle"
            BODY_END -> "document-body"
        }

    companion object {
        fun parse(raw: String?): RunAt = when (raw?.trim()?.lowercase()) {
            "document-start" -> DOCUMENT_START
            "document-idle" -> DOCUMENT_IDLE
            "document-body", "body-end" -> BODY_END
            else -> DOCUMENT_END
        }
    }
}

/**
 * 一个已安装的 UserScript（元数据部分；脚本体在 `scripts/<id>.user.js`）。
 */
@Serializable
data class UserScript(
    val id: String,
    val name: String,
    val namespace: String = "",
    val version: String = "",
    val description: String = "",
    val author: String = "",
    val icon: String = "",
    val matches: List<String> = emptyList(),
    val includes: List<String> = emptyList(),
    val excludes: List<String> = emptyList(),
    val runAt: RunAt = RunAt.DOCUMENT_END,
    val grants: List<String> = emptyList(),
    /**
     * `@require` 依赖（按声明顺序去重）。注入时按这个顺序拼在脚本体之前，
     * 未下载成功的一律跳过，不让缺依赖的脚本卡住整页。
     */
    val requires: List<String> = emptyList(),
    /** `@resource` 资源（按声明顺序去重）。旧索引/备份没有这两个字段时为空。 */
    val resources: List<ScriptResource> = emptyList(),
    /** `@noframes`：只允许在顶层文档执行；旧索引/备份没有此字段时默认 false。 */
    val noFrames: Boolean = false,
    val enabled: Boolean = true,
    val sourceUrl: String? = null,
    val updateUrl: String? = null,
    val downloadUrl: String? = null,
    val installedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val sizeBytes: Int = 0
) {
    /**
     * 是否声明了 GM API。`@grant none` 明确表示不申请任何 GM 权限，即使同时写了其它
     * `@grant` 也按 none 处理（Tampermonkey 的 `@grant none` 优先级最高）。
     */
    val hasGmApi: Boolean
        get() = grants.none { it.trim().equals("none", ignoreCase = true) } &&
            grants.any { it.trim().startsWith("GM_") || it.trim().startsWith("GM.") }

    /** 是否声明了需要下载的依赖（脚本页/注入端据此决定要不要预取）。 */
    val hasDependencies: Boolean get() = requires.isNotEmpty() || resources.isNotEmpty()

    /** `@match` 优先，没有则看 `@include`；`@exclude` 一票否决。 */
    fun matches(url: String): Boolean {
        // addDocumentStartJavaScript 对 http(s)/file 等所有文档都生效；data:、blob:、
        // about: 这类页面没有 host，规则无从判断，脚本只会在那里白跑或报错。
        if (!UrlPatterns.isRunnablePage(url)) return false
        if (excludes.isNotEmpty() && excludes.any { UrlPatterns.matchesGlob(it, url) }) return false
        if (matches.isEmpty() && includes.isEmpty()) return true
        if (matches.any { UrlPatterns.matchesMatchPattern(it, url) }) return true
        if (includes.any { UrlPatterns.matchesGlob(it, url) }) return true
        return false
    }
}
