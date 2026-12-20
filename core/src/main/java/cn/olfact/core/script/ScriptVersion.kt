package cn.olfact.core.script

import java.math.BigInteger

/**
 * UserScript 版本比较（semver 风格，宽容解析）。
 *
 * 规则：
 * - 去掉首尾空白与可选的前导 `v`/`V`；`+build` 元数据忽略（不参与新旧判断）。
 * - 主版本段按 `.` 拆分，逐段数值比较（`1.10 > 1.9`，`1.0 == 1.0.0`）；每段若有非数字后缀
 *   （如 `1.0beta`），数值相同再按后缀字典序比较。
 * - 主版本相同再看 `-prerelease`：正式版 > 预发布版；预发布标识按 semver 规则比较
 *   （数字标识按数值、数字 < 字母数字、前缀相同则标识多者更大）。
 * - 两边都无法解析成数字段时退化为忽略大小写的字典序比较。
 */
object ScriptVersion {

    /** 返回 <0 / 0 / >0，含义同 [Comparable.compareTo]。 */
    fun compare(left: String?, right: String?): Int {
        val a = normalize(left)
        val b = normalize(right)
        if (a == b) return 0
        if (a.isEmpty()) return if (b.isEmpty()) 0 else -1
        if (b.isEmpty()) return 1

        val aMain = a.substringBefore('-')
        val bMain = b.substringBefore('-')
        val main = compareMain(aMain, bMain)
        if (main != 0) return main

        // 预发布：取第一个 `-` 之后的部分（正式版没有 `-` 时为空串）。
        val aPre = if (a.contains('-')) a.substringAfter('-') else ""
        val bPre = if (b.contains('-')) b.substringAfter('-') else ""
        if (aPre == bPre) return 0
        if (aPre.isEmpty()) return 1   // 正式版 > 预发布版
        if (bPre.isEmpty()) return -1
        return comparePrerelease(aPre, bPre)
    }

    /** [candidate] 是否比 [current] 新。 */
    fun isNewer(candidate: String?, current: String?): Boolean = compare(candidate, current) > 0

    private fun normalize(raw: String?): String {
        var v = raw?.trim().orEmpty()
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1)
        // 去掉 build 元数据（`+` 之后）；它不影响优先级。
        v = v.substringBefore('+')
        return v
    }

    private fun compareMain(a: String, b: String): Int {
        val as1 = a.split('.')
        val bs1 = b.split('.')
        val aNumeric = as1.any { it.isNotEmpty() && it.first().isDigit() }
        val bNumeric = bs1.any { it.isNotEmpty() && it.first().isDigit() }
        if (!aNumeric && !bNumeric) return a.compareTo(b, ignoreCase = true).let { if (it == 0) 0 else it }
        val count = maxOf(as1.size, bs1.size)
        for (i in 0 until count) {
            // 缺段等价于 0：1.0 == 1.0.0。
            val x = as1.getOrElse(i) { "0" }
            val y = bs1.getOrElse(i) { "0" }
            val cmp = compareSegment(x, y)
            if (cmp != 0) return cmp
        }
        return 0
    }

    private fun compareSegment(x: String, y: String): Int {
        val xn = leadingNumber(x)
        val yn = leadingNumber(y)
        val xr = x.substring(xn.length)
        val yr = y.substring(yn.length)
        val numberCmp = when {
            xn.isNotEmpty() && yn.isNotEmpty() -> BigInteger(xn).compareTo(BigInteger(yn))
            xn.isNotEmpty() -> 1
            yn.isNotEmpty() -> -1
            else -> 0
        }
        if (numberCmp != 0) return numberCmp
        // 数字部分相等（或两边都无数字）：再比后缀；空后缀小于非空后缀（1.0 == 1.0.0 由缺段空串处理）。
        if (xr.isEmpty() && yr.isEmpty()) return 0
        if (xr.isEmpty()) return -1
        if (yr.isEmpty()) return 1
        return xr.compareTo(yr, ignoreCase = true).let { if (it == 0) 0 else it }
    }

    private fun leadingNumber(s: String): String {
        var end = 0
        while (end < s.length && s[end].isDigit()) end++
        return s.substring(0, end)
    }

    private fun comparePrerelease(a: String, b: String): Int {
        val xs = a.split('.')
        val ys = b.split('.')
        val count = minOf(xs.size, ys.size)
        for (i in 0 until count) {
            val x = xs[i]
            val y = ys[i]
            if (x == y) continue
            val xn = x.isNotEmpty() && x.all { it.isDigit() }
            val yn = y.isNotEmpty() && y.all { it.isDigit() }
            return when {
                xn && yn -> BigInteger(x).compareTo(BigInteger(y))
                xn -> -1  // 数字标识优先级低于字母数字标识
                yn -> 1
                else -> x.compareTo(y, ignoreCase = true).let { if (it == 0) 0 else it }
            }
        }
        return xs.size.compareTo(ys.size)
    }
}
