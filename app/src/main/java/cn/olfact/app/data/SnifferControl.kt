package cn.olfact.app.data

import cn.olfact.app.ui.player.SnifferTip
import cn.olfact.app.ui.player.MediaInfoProbe

/**
 * 嗅探总开关（[K.SNIFF_ENABLED]）的统一生效点：嗅探结果面板页头、空态动作与设置页共用这一份，
 * 避免两处各写一套「改设置 + 停浮球 + 刷新页面钩子」逻辑。
 *
 * - 关闭：立即收掉浮球/提示并清未查看角标；活动渲染器同步摘掉页面钩子、响应探测与请求拦截；
 * - 开启：给当前文档补注入页面钩子并恢复请求拦截（脚本幂等，无需整页重载）；
 * - 没有活动渲染器（例如从播放页进入嗅探）：标记回浏览器时重载，确保下个页面用新配置。
 */
object SnifferControl {

    /** 写入设置并立即生效；[enabled] 与当前值相同时仍会重放一次生效动作（幂等）。 */
    fun applyEnabled(enabled: Boolean) {
        if (AppSettings.get(K.SNIFF_ENABLED) != enabled) {
            AppSettings.set(K.SNIFF_ENABLED, enabled)
        }
        SnifferTip.onSniffEnabledChanged()
        MediaInfoProbe.syncEnabled(enabled)
        val surface = ActiveSurface.current
        if (surface != null) {
            surface.refreshConfig()
        } else {
            RuntimeFlags.reloadPagesOnResume = true
        }
    }
}
