package cn.olfact.core.script

import cn.olfact.core.adblock.UrlTools
import java.security.MessageDigest
import java.util.Locale

/**
 * `// ==UserScript== ... // ==/UserScript==` 元数据解析。
 *
 * 宽容策略：缺 `@name` 用域名兜底；未知 @key 忽略；缺结束标记时把剩余内容当元数据（手抄脚本常见）。
 */
object UserScriptParser {

    data class Parsed(
        val meta: UserScript,
        val body: String,
        val warnings: List<String> = emptyList(),
        /** 头部真正出现过的 @key（小写），用于区分「声明了空值」与「根本没写」。 */
        val keys: Set<String> = emptySet(),
        /** 确实找到 ==UserScript== 块；仅靠裸脚本兜底解析时为 false。 */
        val hasMetadata: Boolean = false
    )

    private const val HEADER_START = "==UserScript=="
    private const val HEADER_END = "==/UserScript=="
    private const val MAX_SOURCE_BYTES = 2 * 1024 * 1024

    fun parse(
        source: String,
        sourceUrl: String? = null,
        id: String? = null,
        now: Long = System.currentTimeMillis()
    ): Parsed? {
        if (source.isBlank()) return null
        if (source.length > MAX_SOURCE_BYTES) return null

        val start = source.indexOf(HEADER_START)
        if (start < 0) {
            val fallbackName = sourceUrl?.let { UrlTools.hostOf(it) }?.takeIf { it.isNotEmpty() } ?: "未命名脚本"
            return Parsed(
                meta = UserScript(
                    id = id ?: hashId(fallbackName, sourceUrl ?: fallbackName),
                    name = fallbackName,
                    sourceUrl = sourceUrl,
                    installedAt = now,
                    updatedAt = now,
                    sizeBytes = source.length
                ),
                body = source,
                warnings = listOf("没有 ==UserScript== 元数据块，按裸脚本安装"),
                hasMetadata = false
            )
        }

        val end = source.indexOf(HEADER_END, start)
        val metaBlock: String
        val body: String
        if (end < 0) {
            metaBlock = source.substring(start + HEADER_START.length)
            body = ""
        } else {
            metaBlock = source.substring(start + HEADER_START.length, end)
            body = source.substring(end + HEADER_END.length)
        }

        var name = ""
        var namespace = ""
        var version = ""
        var description = ""
        var author = ""
        var icon = ""
        var runAt = RunAt.DOCUMENT_END
        var updateUrl: String? = null
        var downloadUrl: String? = null
        val matches = ArrayList<String>()
        val includes = ArrayList<String>()
        val excludes = ArrayList<String>()
        val grants = ArrayList<String>()
        val requires = LinkedHashSet<String>()
        // key 是资源名（GM_getResourceText 的查找键）；同名以最后一次声明为准，
        // 但保留首次出现的位置，顺序与用户抄下来的顺序一致。
        val resources = LinkedHashMap<String, ScriptResource>()
        val warnings = ArrayList<String>()
        var noFrames = false
        val keys = LinkedHashSet<String>()

        for (rawLine in metaBlock.lineSequence()) {
            val line = rawLine.trim().removePrefix("//").removePrefix("*").trim()
            if (line.isEmpty() || !line.startsWith("@")) continue
            val space = line.indexOfFirst { it.isWhitespace() }
            val key = if (space < 0) line.substring(1) else line.substring(1, space)
            val value = if (space < 0) "" else line.substring(space + 1).trim()
            val lowerKey = key.lowercase(Locale.US)
            if (value.isEmpty() && lowerKey != "grant" && lowerKey != "noframes" && lowerKey != "match") continue
            keys.add(lowerKey)
            when (lowerKey) {
                "name" -> name = value
                "namespace" -> namespace = value
                "version" -> version = value
                "description" -> description = value
                "author" -> author = value
                "icon" -> icon = value
                "match" -> {
                    // 保留无效声明，否则只写了无效规则的脚本会退化为全站生效。
                    if (!UrlPatterns.isValidMatchPattern(value)) warnings.add("无效 @match，不会命中：$value")
                    matches.add(value)
                }
                "include" -> if (value.isNotEmpty()) {
                    UrlPatterns.regexSyntaxError(value)?.let { warnings.add("忽略非法 @include 正则 /$value/：$it") }
                    includes.add(value)
                }
                "exclude" -> if (value.isNotEmpty()) {
                    UrlPatterns.regexSyntaxError(value)?.let { warnings.add("忽略非法 @exclude 正则 /$value/：$it") }
                    excludes.add(value)
                }
                "run-at" -> runAt = RunAt.parse(value)
                "grant" -> if (value.isNotEmpty()) grants.add(value)
                "noframes" -> noFrames = true
                "updateurl" -> updateUrl = value.ifBlank { null }
                "downloadurl" -> downloadUrl = value.ifBlank { null }
                "require" -> {
                    val url = ScriptDependencyRules.normalizeUrl(value)
                    if (url == null) {
                        warnings.add("忽略不受支持的 @require（只支持 http/https 绝对地址）：$value")
                    } else if (requires.size >= ScriptDependencyRules.MAX_DEPENDENCIES) {
                        warnings.add("脚本声明的 @require 超过 ${ScriptDependencyRules.MAX_DEPENDENCIES} 个，多余项被忽略")
                    } else {
                        // LinkedHashSet：同一 URL 重复声明只下载一次，顺序保持第一次出现的位置。
                        requires.add(url)
                    }
                }
                "resource" -> {
                    val resource = ScriptDependencyRules.parseResource(value)
                    if (resource == null) {
                        warnings.add("忽略不受支持的 @resource（只支持 http/https 绝对地址）：$value")
                    } else if (resources.size >= ScriptDependencyRules.MAX_DEPENDENCIES) {
                        warnings.add("脚本声明的 @resource 超过 ${ScriptDependencyRules.MAX_DEPENDENCIES} 个，多余项被忽略")
                    } else {
                        val previous = resources[resource.name]
                        if (previous != null && previous.url == resource.url) {
                            warnings.add("重复的 @resource 已忽略：${resource.name}")
                        } else {
                            if (previous != null) {
                                warnings.add("重复的 @resource 名称「${resource.name}」按后一个声明为准")
                            }
                            resources[resource.name] = ScriptResource(resource.name, resource.url)
                        }
                    }
                }
                else -> Unit
            }
        }

        val finalName = name.ifBlank {
            sourceUrl?.let { UrlTools.hostOf(it) }?.takeIf { it.isNotEmpty() } ?: "未命名脚本"
        }
        val meta = UserScript(
            id = id ?: hashId(namespace, finalName),
            name = finalName,
            namespace = namespace,
            version = version,
            description = description,
            author = author,
            icon = icon,
            matches = matches,
            includes = includes,
            excludes = excludes,
            runAt = runAt,
            grants = grants,
            requires = requires.toList(),
            resources = resources.values.toList(),
            noFrames = noFrames,
            enabled = true,
            sourceUrl = sourceUrl,
            updateUrl = updateUrl,
            downloadUrl = downloadUrl,
            installedAt = now,
            updatedAt = now,
            sizeBytes = source.length
        )
        return Parsed(meta, body.trimStart('\n', '\r'), warnings = warnings, keys = keys, hasMetadata = true)
    }

    /** 同一 namespace+name 视为同一脚本，重复安装等于"更新"。 */
    fun hashId(namespace: String, name: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest("$namespace|$name".toByteArray())
        return digest.take(8).joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}
