package cn.olfact.app.ui.browser

/**
 * 长按菜单的图片判定（纯逻辑，单测覆盖）。
 *
 * - 内核说这次长按命中了图片（地址也一致）→ 图片菜单；
 * - 否则退回 URL 后缀兜底：链接本身指向图片（`.../photo.png`）时仍给「全屏查看」，
 *   与旧行为一致；命中结果属于别的页面/拿不到时也不会误给图片菜单。
 *
 * 单独成文件（而不是留在 [LongPressSheet] 里）是为了让纯 JVM 用例能直接编译它：
 * LongPressSheet 依赖 WebView / PopupWindow，进不了轻量 harness。
 */
internal fun resolveImageHit(
    pressedUrl: String,
    hitUrl: String?,
    hitTargetIsImage: Boolean,
    urlLooksLikeImage: Boolean
): Boolean = (hitUrl == pressedUrl && hitTargetIsImage) || urlLooksLikeImage
