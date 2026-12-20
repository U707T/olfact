package cn.olfact.app.ui.player

import android.app.Activity
import cn.olfact.app.nav.Nav

/**
 * 「嗅探结果」面板入口（兼容旧调用方）。
 *
 * 面板已从早期的底部 Dialog 换成 [SheetPageView] 一级面板页 [SnifferFragment]：
 * 全资源分类（视频/音频/图片/文档/脚本/接口/其他）、搜索、排序、多选、详情与 cURL。
 *
 * - [show]：由主菜单「悬浮嗅探」、播放页「更多」、嗅探浮条调用；以 [Nav.toggleOverlay] 叠在
 *   当前页面之上（和「历史 / 书签 / UA 切换」等一级面板一致）。
 * - [dismiss]：Activity 销毁时统一收起；仅当最上层是 [SnifferFragment] 时才 pop，
 *   不会误关别的面板/页面（例如从播放页打开时，下层是 PlayerFragment）。
 */
object SnifferSheet {

    fun show(activity: Activity) {
        // 打开面板即视为「看过嗅探结果」，主菜单角标清零。
        SnifferTip.markSeen()
        // 已经在面板里（例如浮条还挂着、又点了一次）：不要 toggle 成关闭。
        if (Nav.current() is SnifferFragment) return
        runCatching {
            Nav.toggleOverlay(SnifferFragment()) { it is SnifferFragment }
        }
    }

    fun dismiss() {
        val top = Nav.current() as? SnifferFragment ?: return
        // Activity 正在销毁/收尾时不 pop：FragmentManager 可能已在执行事务或已保存状态，
        // 让系统随宿主一起回收即可（MainActivity.onDestroy 会调用这里）。
        val host = top.activity
        if (host == null || host.isFinishing || host.isDestroyed) return
        runCatching { Nav.pop() }
    }
}
