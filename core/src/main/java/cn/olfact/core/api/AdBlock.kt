package cn.olfact.core.api

/**
 * 广告拦截钩子。B4 实现（`core/adblock`），B2 在请求链路与页面注入处调用。
 *
 * 约定：
 * - [shouldBlock] 必须够快（主线程同步调用场景），实现内部自己缓存规则。
 * - [cosmeticCss] 返回可直接 `insertCSS` 的样式串，无命中返回空串。
 */
interface AdBlockHook {
    /**
     * @param url 待判定资源地址（绝对 URL）
     * @param pageHost 当前页面 host（小写、不含端口），用于 $domain= 规则与白名单
     */
    fun shouldBlock(url: String, pageHost: String): Boolean

    /**
     * 带资源类型的判定。WebView 的 shouldInterceptRequest 只给 URL / headers，
     * 调用方按 Accept、Sec-Fetch-Dest、扩展名等推断后传入，避免 `$script/$image/$xmlhttprequest`
     * 等带类型选项的规则因为类型永远落到 OTHER 而失效。
     *
     * 默认实现退回 [shouldBlock]，旧的测试替身无需修改。
     */
    fun shouldBlock(url: String, pageHost: String, type: String): Boolean = shouldBlock(url, pageHost)

    /** 元素隐藏规则，按页面 host 生成 CSS。 */
    fun cosmeticCss(pageHost: String): String

    /** 计数 +1（拦截成功后调用，供设置页统计）。 */
    fun recordBlocked()
}
