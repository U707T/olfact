package cn.olfact.app.ui.browser

/**
 * 网页全屏（HTML5 custom view）的宿主交接规则。
 *
 * - 宿主被摘成 null（切后台、系统文件选择器、来电）或重新挂回**同一个**宿主
 *   （返回前台、View 重建）都只是「暂时离开」，正在播放的全屏要留着；
 * - 只有换成**另一个**宿主时才需要先收掉，避免把 A 标签的视频盖到 B 标签或别的页面上。
 *
 * 单独抽出来是因为 `attachHost` 同时承担「暂停」「恢复」「换页」三种语义，
 * 混在一个条件里很容易再次写成「回前台就关全屏」。
 */
internal fun <T : Any> shouldEndCustomViewOnHostChange(previous: T?, next: T?): Boolean =
    previous != null && next != null && previous !== next
