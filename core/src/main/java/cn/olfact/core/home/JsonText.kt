package cn.olfact.core.home

/**
 * 极小的 JSON 文本工具（只处理「字符串字段」这一层）。
 *
 * 为什么不用 org.json / kotlinx.serialization：
 * - core 的 `home` 包要被纯 JVM 单测直接编译（core/tools/test-core-ai.ps1），而 org.json 只有
 *   Android 运行时才有；引入 kotlinx.serialization 又会让「手写一行 JSON」变成一整层 @Serializable 模型。
 * - 我们只需要读写「对象数组 + 字符串字段」，字段结构固定，几十行状态机就够，且不依赖任何库。
 *
 * 解析是**容错**的：遇到坏数据只丢坏的那一项/字段，不抛异常——首页快捷方式文件被外部改坏时，
 * 首页要还能打开，而不是启动即崩。
 */
internal object JsonText {

    /** 读一个 JSON 字符串字面量；[start] 必须指向起始双引号。返回反转义后的文本和结束后的下标。 */
    fun readString(text: String, start: Int): Pair<String, Int>? {
        if (start >= text.length || text[start] != '"') return null
        val out = StringBuilder()
        var i = start + 1
        while (i < text.length) {
            when (val c = text[i]) {
                '"' -> return out.toString() to (i + 1)
                '\\' -> {
                    i++
                    if (i >= text.length) return null
                    when (val esc = text[i]) {
                        '"', '\\', '/' -> out.append(esc)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (i + 4 >= text.length) return null
                            val hex = text.substring(i + 1, i + 5)
                            val code = hex.toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            i += 4
                        }
                        else -> return null
                    }
                }
                else -> out.append(c)
            }
            i++
        }
        return null
    }

    /** 转义成 JSON 字符串字面量（含两侧引号）。 */
    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c < ' ') out.append("\\u").append(c.code.toString(16).padStart(4, '0')) else out.append(c)
            }
        }
        out.append('"')
        return out.toString()
    }

    /**
     * 扫出文本里所有「顶层对象」，每个对象解析成 `字段名 -> 字符串值`。
     *
     * 数组/对象嵌套用花括号深度判断，字符串里的花括号不算结构；解析不出的对象直接跳过。
     * 非字符串字段（数字/布尔/null）按字面文本返回，调用方按需忽略——快捷方式里全是字符串，
     * 更新检查读 GitHub Release 时才会遇到数字字段。
     */
    fun objects(text: String): List<Map<String, String>> {
        val result = ArrayList<Map<String, String>>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '{') {
                i++
                continue
            }
            val end = matchObjectEnd(text, i)
            if (end < 0) break
            parseObject(text, i + 1, end)?.let(result::add)
            i = end + 1
        }
        return result
    }

    /** 从 [text] 里读第一个名为 [name] 的字符串字段（用于扁平对象）。 */
    fun stringField(text: String, name: String): String? {
        val objects = objects(text)
        for (obj in objects) obj[name]?.let { return it }
        // 顶层不是对象数组时（例如直接给一个 JSON 对象），用同样的扫描再兜一次：
        // objects() 已经覆盖单个对象（文本里只有一个 `{...}`），这里无需额外处理。
        return null
    }

    private fun matchObjectEnd(text: String, start: Int): Int {
        var depth = 0
        var i = start
        var inString = false
        var escaped = false
        while (i < text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '{' -> depth++
                !inString && c == '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    /**
     * 解析一个对象体（[from] 到 [to] 之间，不含外层花括号），只采集**当前层级**的字段。
     *
     * 嵌套的对象/数组必须整体跳过：GitHub Release 的 `author` 与 `assets[].uploader` 里也有
     * `html_url`，若任何层级的同名键都写进同一个 map，后写的会覆盖顶层值（检查更新会把
     * 作者/上传者的主页当成发布页）。非字符串字面量（true/false/null/数字）原样保留成字面文本，
     * 调用方按需忽略。
     */
    private fun parseObject(text: String, from: Int, to: Int): Map<String, String>? {
        val map = LinkedHashMap<String, String>()
        var i = from
        while (i < to) {
            // 每轮都从「当前层级的字段名」开始：跳过分隔逗号和空白。
            while (i < to && (text[i] == ',' || text[i].isWhitespace())) i++
            if (i >= to || text[i] != '"') break
            val key = readString(text, i) ?: break
            i = key.second
            while (i < to && text[i].isWhitespace()) i++
            if (i >= to || text[i] != ':') break
            i++
            while (i < to && text[i].isWhitespace()) i++
            if (i >= to) break
            when (text[i]) {
                '"' -> {
                    val value = readString(text, i) ?: break
                    map[key.first] = value.first
                    i = value.second
                }

                '{', '[' -> {
                    // 嵌套对象/数组：整个跳过，内部的同名键不能覆盖当前层级的字段。
                    i = skipNested(text, i) ?: break
                }

                else -> {
                    // 非字符串字面量：读到本层的下一个逗号（或对象结束）为止，原样保留。
                    val start = i
                    while (i < to && text[i] != ',') i++
                    map[key.first] = text.substring(start, i).trim()
                }
            }
        }
        return map
    }

    /**
     * 从 [start]（指向 `{` 或 `[`）跳过一个完整的嵌套值，返回其后的下标；括号不配对返回 null。
     * 字符串里的括号不算结构，转义规则与 [readString] 一致。
     */
    private fun skipNested(text: String, start: Int): Int? {
        var depth = 0
        var i = start
        var inString = false
        var escaped = false
        while (i < text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                !inString && (c == '{' || c == '[') -> depth++
                !inString && (c == '}' || c == ']') -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
            i++
        }
        return null
    }
}
