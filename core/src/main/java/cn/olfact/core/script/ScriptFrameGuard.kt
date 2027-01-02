package cn.olfact.core.script

/**
 * 生成注入脚本开头的「当前 frame URL 守卫」。
 *
 * 背景：document-start 脚本通过 WebView `addDocumentStartJavaScript` 注册，origin 规则
 * （见 [ScriptOriginRules]）只表达 scheme+host+port，因此主页面 `/allowed` 命中脚本时，
 * 同源 iframe `/excluded` 也会被注入执行，绕过 `@match/@include/@exclude` 的完整 URL
 * 语义。document-end/idle 走主文档 `evaluateJavascript`，本来只注入主文档；这里仍统一
 * 加守卫，让所有注入点都以「当前 frame 的 location.href」重新判断一次规则。
 *
 * 匹配语义完全复用 [UrlPatterns] 与 [UserScript.matches]：
 * - `@exclude` 优先，任一命中就不执行；
 * - `@match` 与 `@include` 取并集；两者都为空 = 全站（仍要求可运行页面 scheme）；
 * - 规则在 Kotlin 侧先按用户脚本原有逻辑编译成 Java 正则，再把等价源码/flags 交给 JS
 *   `RegExp`；非法或超长规则与 [UserScript.matches] 一样按「不命中」处理；
 * - 超长 URL（> [UrlPatterns.MAX_URL_LENGTH]）同样不参与规则匹配。
 *
 * Java 正则与 JS 正则并非完全等价。无法安全搬到 JS 的写法（`\p{}`、字符类交集、
 * Java 专有转义、`x` 标志等）一律按「不安全」保守处理：
 * - `@match/@include` 的规则直接丢弃：只会少注入，不会多注入；
 * - `@exclude` 的规则无法复现时整个守卫固定返回 false：宁可不执行，也不越过排除规则。
 *
 * 生成的守卫是 IIFE 顶部的一条前置语句，变量全部关在嵌套函数里，不向脚本顶层作用域
 * 泄漏；顶层文档命中时脚本的执行与原实现等价。守卫自身不抛出异常：任何异常都按
 * 「不命中」返回 false（失败关闭）。
 */
object ScriptFrameGuard {

    /** 一条已编译并验证可安全搬到 JS 的规则。 */
    internal data class JsRule(val source: String, val flags: String)

    /** 生成结果摘要：纯 JVM 测试可直接断言，不必在测试里解析 JS 文本。 */
    internal data class Plan(
        val hasRules: Boolean,
        val includes: List<JsRule>,
        val excludes: List<JsRule>,
        val alwaysBlocked: Boolean
    )

    /** 供测试/调用方检查本次守卫实际采用的规则；与 [guard] 共用同一份编译结果。 */
    internal fun plan(script: UserScript): Plan = buildPlan(script)

    /**
     * 生成插在脚本 IIFE 最前面的守卫语句（以换行结尾）。
     *
     * `@noframes` 的 `window.top` 守卫由 [GmBridge] 放在它前面，两者互不替代。
     */
    fun guard(script: UserScript): String {
        val plan = buildPlan(script)
        return buildString(256) {
            // 用嵌套 IIFE 返回值判断：return 属于外层脚本 IIFE，变量不泄漏到脚本作用域。
            // 用 `this` 而不是 `window`/`RegExp`：用户脚本顶层的 var/function 会提升到外层
            // IIFE 作用域，若其声明了同名变量，直接引用全局名会被遮蔽；非严格模式 IIFE 的
            // this 就是 window（包装层在用户代码前有语句，用户代码里的 "use strict" 不会
            // 成为函数指令序言）。
            append("if(!(function(){try{\n")
            append("var g=this;\n")
            append("if(!g||!g.location)return false;\n")
            append("var h=g.location.href;\n")
            append("if(typeof h!==\"string\")return false;\n")
            // 与 UrlPatterns.isRunnablePage 一致：只接受 http/https/file。
            append("var i=h.indexOf(\":\"),s=(i<0?h:h.substring(0,i)).toLowerCase();\n")
            append("if(s!==\"http\"&&s!==\"https\"&&s!==\"file\")return false;\n")
            if (plan.alwaysBlocked) {
                // 存在无法等价复现的 @exclude：无法保证排除语义，失败关闭。
                append("return false;\n")
            } else {
                if (plan.excludes.isNotEmpty()) {
                    append("if(h.length<=").append(UrlPatterns.MAX_URL_LENGTH).append("&&(")
                    append(plan.excludes.joinToString("||") { testExpr(it) })
                    append("))return false;\n")
                }
                if (!plan.hasRules) {
                    // 没有 @match/@include：全站脚本，前面已检查 scheme 与 exclude。
                    append("return true;\n")
                } else if (plan.includes.isEmpty()) {
                    // 有规则但没有任何可安全匹配的规则（全部非法/超长/不安全）：不命中。
                    append("return false;\n")
                } else {
                    // 超长 URL 与 Kotlin 侧一致不参与规则匹配；exclude 块同样已按长度跳过。
                    append("if(h.length>").append(UrlPatterns.MAX_URL_LENGTH).append(")return false;\n")
                    append("return ").append(plan.includes.joinToString("||") { testExpr(it) }).append(";\n")
                }
            }
            append("}catch(e){return false;}})())return;\n")
        }
    }

    // ------------------------------------------------------------------ 规则编译

    private sealed interface Converted {
        /** 可等价搬到 JS 的规则。 */
        data class Ready(val rule: JsRule) : Converted

        /** Kotlin 侧本来就不命中：丢弃即可，与 [UserScript.matches] 等价。 */
        data object Ignore : Converted

        /** Kotlin 侧能匹配，但无法安全生成等价 JS 正则。 */
        data object Unsafe : Converted
    }

    private fun buildPlan(script: UserScript): Plan {
        val excludes = ArrayList<JsRule>()
        var alwaysBlocked = false
        for (pattern in script.excludes) {
            when (val converted = convertGlob(pattern)) {
                is Converted.Ready -> excludes.add(converted.rule)
                Converted.Ignore -> Unit
                Converted.Unsafe -> {
                    // 排除规则无法复现时不能继续：否则脚本会注入到本应排除的 frame。
                    alwaysBlocked = true
                    break
                }
            }
        }
        if (alwaysBlocked) {
            return Plan(
                hasRules = script.matches.isNotEmpty() || script.includes.isNotEmpty(),
                includes = emptyList(),
                excludes = excludes,
                alwaysBlocked = true
            )
        }
        val includes = ArrayList<JsRule>()
        for (pattern in script.matches) {
            when (val converted = convertMatchPattern(pattern)) {
                is Converted.Ready -> includes.add(converted.rule)
                // include 规则少一条只会少注入，按不命中丢弃是安全的。
                Converted.Ignore, Converted.Unsafe -> Unit
            }
        }
        for (pattern in script.includes) {
            when (val converted = convertGlob(pattern)) {
                is Converted.Ready -> includes.add(converted.rule)
                Converted.Ignore, Converted.Unsafe -> Unit
            }
        }
        return Plan(
            hasRules = script.matches.isNotEmpty() || script.includes.isNotEmpty(),
            includes = includes,
            excludes = excludes,
            alwaysBlocked = false
        )
    }

    private fun convertMatchPattern(pattern: String): Converted {
        val regex = UrlPatterns.matchPatternRegex(pattern) ?: return Converted.Ignore
        return toJsRule(regex)?.let { Converted.Ready(it) } ?: Converted.Unsafe
    }

    private fun convertGlob(pattern: String): Converted {
        val regex = UrlPatterns.globRegex(pattern) ?: return Converted.Ignore
        return toJsRule(regex)?.let { Converted.Ready(it) } ?: Converted.Unsafe
    }

    /**
     * Java [Regex] → JS 等价的源码与 flags。
     *
     * 只保留 `i`/`m`/`s` 三个一一对应的标志；Kotlin 侧忽略的 `u/g/y/d/v` 同样不带入 JS
     * （尤其 `g`/`y` 会让 `test` 带状态）。`x`（COMMENTS）与 Java 专有写法无法等价复现，
     * 返回 null 交由调用方按「不安全」处理。
     */
    private fun toJsRule(regex: Regex): JsRule? {
        if (RegexOption.COMMENTS in regex.options) return null
        val flags = buildString(3) {
            if (RegexOption.IGNORE_CASE in regex.options) append('i')
            if (RegexOption.MULTILINE in regex.options) append('m')
            if (RegexOption.DOT_MATCHES_ALL in regex.options) append('s')
        }
        if (!isJsSafeRegex(regex.pattern)) return null
        return JsRule(regex.pattern, flags)
    }

    private fun testExpr(rule: JsRule): String =
        "new g.RegExp(" + jsString(rule.source) + "," + jsString(rule.flags) + ").test(h)"

    private fun isQuantifierBody(body: String): Boolean {
        if (body.isEmpty()) return false
        var i = 0
        while (i < body.length && body[i] in '0'..'9') i++
        if (i == 0) return false
        if (i == body.length) return true
        if (body[i] != ',') return false
        i++
        while (i < body.length && body[i] in '0'..'9') i++
        return i == body.length
    }

    /**
     * 保守判断一条 Java 正则在 JS 中是否语义一致。
     *
     * 放行两套引擎一致或差异可忽略的部分（字面量、分组、`|`、量词、`\d/\w/\s`、`\xhh`、
     * `\uhhhh`、前后查找、命名分组等）；遇到 Java 专有语法或语义不同的写法返回 false。
     * 这里不追求完整语法分析：宁可误拒（少注入），不可误放（越过规则多注入）。
     */
    private fun isJsSafeRegex(pattern: String): Boolean {
        var i = 0
        var inClass = false
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\') {
                if (i + 1 >= pattern.length) return false
                val next = pattern[i + 1]
                when (next) {
                    // Java 专有或与 JS 语义不同的转义：\Q\E 引用、\A\z\Z\G 锚点、\R/\X 行与
                    // 字素、\h/\H/\v/\V 空白、\N 命名字符、\p/\P 属性、\a/\e 控制字符。
                    'Q', 'E', 'A', 'z', 'Z', 'G', 'R', 'h', 'H', 'v', 'V', 'X', 'N', 'p', 'P', 'a', 'e' -> return false
                    // JS 不支持 \x{...}；\u{...} 只在 u 模式下有效，而 Kotlin 侧 u 标志被忽略。
                    'x', 'u' -> if (i + 2 < pattern.length && pattern[i + 2] == '{') return false
                    // 行终止符两侧处理不同，保守拒绝。
                    '\n', '\r', '\u2028', '\u2029' -> return false
                    // 反斜杠后紧跟 < / > 是 Java 的普通转义；为了能安全转义 </script> 直接拒绝。
                    '<', '>' -> return false
                }
                // 反斜杠后跟控制字符同样保守拒绝。
                if (next < ' ') return false
                i += 2
                continue
            }
            if (c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029') return false
            if (inClass) {
                when (c) {
                    ']' -> inClass = false
                    // Java 支持嵌套字符类 [a[b]]，JS 把内部的 [ 当字面量。
                    '[' -> return false
                    // Java 字符类交集 [a-z&&[^b]]，JS 没有 && 语义。
                    '&' -> if (i + 1 < pattern.length && pattern[i + 1] == '&') return false
                }
                i++
                continue
            }
            when (c) {
                '[' -> inClass = true
                '(' -> {
                    if (i + 1 < pattern.length && pattern[i + 1] == '?') {
                        // JS 同样支持 (?: (?= (?! (?<name> (?<= (?<!；其余 Java 构造
                        // （(?i) 内联标志、(?> 原子组、(?# 注释等）一律拒绝。
                        val next = pattern.getOrNull(i + 2)
                        if (next != ':' && next != '=' && next != '!' && next != '<') return false
                    }
                }
                // Java 占有量词 *+ / ++ / ?+（JS 不支持且解析结果不同）。
                '*', '+', '?' -> if (i + 1 < pattern.length && pattern[i + 1] == '+') return false
                '{' -> {
                    val close = pattern.indexOf('}', i + 1)
                    if (close > i && isQuantifierBody(pattern.substring(i + 1, close))) {
                        // Java 占有量词 {m,n}+；惰性 {m,n}? 两边一致，放行。
                        if (close + 1 < pattern.length && pattern[close + 1] == '+') return false
                        i = close + 1
                        continue
                    }
                }
            }
            i++
        }
        return true
    }

    /**
     * JS 字符串字面量（带引号）。额外转义 `<`/`>`，避免规则里的 `</script>` 原样出现在
     * 注入文本中；转义后 JS 字符串求值结果不变，正则语义也不变。
     */
    internal fun jsString(text: String): String {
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
                '<' -> sb.append("\\u003c")
                '>' -> sb.append("\\u003e")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
