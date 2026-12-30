package cn.olfact.app.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.DohAwareHttp
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.ai.AiActions
import cn.olfact.app.ui.ai.AiMode
import cn.olfact.app.ui.bookmark.BookmarkEditDialog
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.download.AddDownloadSheet
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 长按链接/图片菜单，对齐原版截图 `docs/refs/02-浏览-长按菜单.jpg`：
 *
 * - 锚在手指位置的白色浮层：**无分隔线**、圆角约 14dp、行高 40dp、文字 15sp、
 *   左右内边距 15dp，宽度按最长文案自适应；
 * - 原版图片菜单的顺序是 全屏查看 / 保存图片 / 看图模式 / 复制链接 / 识别二维码 /
 *   拦截网页元素 / 拦截过滤网址。rc28 已全部接上真实后端：
 *   全屏查看/看图模式 → [ImageViewerActivity]；拦截网页元素 → [ElementPicker] +
 *   `CosmeticRuleStore`；拦截过滤网址 → `ManualFilterStore`；保存图片 → 下载中心；
 *   识别二维码 → 下载图片后本地 ZXing 解码；
 * - 链接/普通长按保留真实动作：新标签页打开 / 复制链接 / 下载 / 加入书签 / 分享 /
 *   AI 总结本页 / AI 翻译本页 / 页内查找 / 刷新。
 *
 * [show] 保留底部 Sheet 作为兜底（没有坐标时，例如无障碍/非触摸触发）。
 */
object LongPressSheet {

    private data class Action(val label: String, val iconRes: Int = 0, val action: () -> Unit)

    /** 当前显示的浮层：重复长按时先收起旧的。 */
    private var currentPopup: PopupWindow? = null

    /** Activity 销毁时清掉静态引用。 */
    fun dismiss() {
        currentPopup?.takeIf { it.isShowing }?.dismiss()
        currentPopup = null
    }

    fun show(context: Context, url: String?, title: String?, onFind: (() -> Unit)? = null) {
        val target = url?.takeIf { it.isNotBlank() }
        val sheet = Sheet(context).title(title?.takeIf { it.isNotBlank() } ?: "页面操作")
        if (target != null) sheet.subtitle(target)
        actions(context, url, title, onFind).forEach { action ->
            sheet.addRow(ListRow(context).apply {
                this.title = action.label
                if (action.iconRes != 0) setIcon(action.iconRes)
                onRowClick = {
                    sheet.dismiss()
                    action.action()
                }
            })
        }
        sheet.show()
    }

    /** 锚定浮层：x/y 是 WebView 内的坐标，anchor 用来换算屏幕位置。 */
    fun showAt(
        context: Context,
        url: String?,
        title: String?,
        anchor: View,
        x: Float,
        y: Float,
        onFind: (() -> Unit)? = null
    ) {
        val items = actions(context, url, title, onFind)
        if (items.isEmpty()) return
        currentPopup?.takeIf { it.isShowing }?.dismiss()

        // 44dp：与 AnchoredMenu 统一；这个浮层是贴着手指弹的，40dp 更容易点成相邻项。
        val rowHeight = context.dpF(44f)
        val paddingH = context.dpF(15f)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        var popup: PopupWindow? = null
        items.forEach { item ->
            val row: View = if (item.iconRes != 0) {
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(paddingH, 0, paddingH, 0)
                    isClickable = true
                    isFocusable = true
                    background = ContextCompat.getDrawable(context, cn.olfact.core.R.drawable.uikit_ripple_row)
                    addView(ImageView(context).apply {
                        setImageResource(item.iconRes)
                        imageTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(context, R.color.text_primary)
                        )
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(context.dpF(22f), context.dpF(22f)).apply {
                        marginEnd = context.dpF(12f)
                    })
                    addView(TextView(context).apply {
                        text = item.label
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                    })
                    setOnClickListener {
                        popup?.dismiss()
                        item.action()
                    }
                }
            } else {
                TextView(context).apply {
                    text = item.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    gravity = Gravity.CENTER
                    ellipsize = TextUtils.TruncateAt.END
                    maxLines = 1
                    setPadding(paddingH, 0, paddingH, 0)
                    isClickable = true
                    isFocusable = true
                    background = ContextCompat.getDrawable(context, cn.olfact.core.R.drawable.uikit_ripple_row)
                    setOnClickListener {
                        popup?.dismiss()
                        item.action()
                    }
                }
            }
            column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight))
        }

        val metrics = context.resources.displayMetrics
        // 先量内容宽度（无分隔线、按最长文案自适应），再以该宽度量高度。
        column.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val width = column.measuredWidth
            .coerceIn(context.dpF(120f), (metrics.widthPixels - context.dpF(32f)).coerceAtLeast(context.dpF(120f)))
        column.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val maxHeight = (metrics.heightPixels * 0.62f).toInt()
        val height = column.measuredHeight.coerceIn(1, maxHeight)
        // 条目多到放不下时允许滚动（原版 XPopup 列表同样可滚动），避免内容被裁掉。
        val content: View = if (column.measuredHeight > maxHeight) {
            ScrollView(context).apply { addView(column) }
        } else {
            column
        }

        // 圆角底放在内容容器上，入场动画才能连背景一起演（与 AnchoredMenu 同一口径）。
        val shell = android.widget.FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = context.dpF(18f).toFloat()
                setColor(ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_drawer_bg))
                setStroke(
                    context.resources.displayMetrics.density.coerceAtLeast(1f).toInt(),
                    ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_divider)
                )
            }
            addView(
                content,
                android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        popup = PopupWindow(shell, width, height, true).apply {
            // PopupWindow 的 background 在 Kotlin 里只有 getter，必须走 setter。
            setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            elevation = context.dpF(12f).toFloat()
            isOutsideTouchable = true
            isFocusable = true
        }
        currentPopup = popup
        popup.setOnDismissListener { if (currentPopup === popup) currentPopup = null }

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val margin = context.dpF(8f)
        val screenX = (location[0] + x.toInt()).coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))
        // 首项别正好压在指腹下：整体再下移一点（原版也是手指右下方展开）。
        val screenY = (location[1] + y.toInt() + context.dpF(6f))
            .coerceIn(margin, (metrics.heightPixels - height - margin).coerceAtLeast(margin))
        shell.alpha = 0f
        shell.scaleX = 0.92f
        shell.scaleY = 0.92f
        shell.pivotX = 0f
        shell.pivotY = 0f
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, screenX, screenY)
        shell.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).start()
    }

    private fun actions(
        context: Context,
        url: String?,
        title: String?,
        onFind: (() -> Unit)?
    ): List<Action> {
        val target = url?.takeIf { it.isNotBlank() }
        val isImage = target != null && isImageHit(target)
        val out = mutableListOf<Action>()
        if (target != null) {
            // 原版菜单里「新窗口打开」与「后台打开」是两个意思：前者切过去看，
            // 后者只加标签不抢当前页。此前两者都走 selectNew = false，点「新窗口打开」
            // 页面和地址栏都不动，属于功能误导（AUD-01）。
            val openInNewWindow = Action("新窗口打开", iconRes = R.drawable.orig_tab_add) {
                val tab = BrowserSession.openDerived(
                    sourceTabId = BrowserSession.currentId,
                    url = target,
                    selectNew = true
                )
                // 切到新标签：换绑渲染器、地址栏、底栏标签计数一起走同一条路径。
                (Nav.current() as? BrowserFragment)?.showTab(tab.id)
                (context as? cn.olfact.app.MainActivity)?.refreshBottomBar()
                Nav.toast("已在新窗口打开")
            }
            val openInBackgroundTab = Action("后台打开新标签页", iconRes = R.drawable.orig_tab_add) {
                // 图片菜单的「在新标签页打开」沿用后台语义：不抢当前页，否则地址栏和
                // currentId 会错位；底栏标签计数必须补刷新，否则角标停在旧值（AUD-01）。
                BrowserSession.openDerived(
                    sourceTabId = BrowserSession.currentId,
                    url = target,
                    selectNew = false
                )
                (context as? cn.olfact.app.MainActivity)?.refreshBottomBar()
                Nav.toast("已在后台标签页打开")
            }
            val copyLink = Action("复制链接", iconRes = R.drawable.ic_copy) { copy(context, target) }
            val bookmark = Action("加入书签", iconRes = R.drawable.ic_bookmark_add) {
                // 链接长按「加入书签」同样走原版预填弹窗，保存口径与主菜单「加书签」一致。
                BookmarkEditDialog.add(
                    context = context,
                    initialTitle = title?.takeIf { it.isNotBlank() } ?: target,
                    initialUrl = target,
                    initialFolder = BookmarkEditDialog.currentFolder(context)
                )
            }
            val favorite = Action("收藏此链接", iconRes = R.drawable.ic_star) {
                val added = runCatching {
                    FavoriteStore.add(
                        context,
                        title?.takeIf { it.isNotBlank() } ?: target,
                        target,
                        sourcePage = BrowserSession.current()?.url
                    )
                }.getOrDefault(false)
                Nav.toast(if (added) "已加入收藏" else "该链接已在收藏中")
            }
            val share = Action("分享", iconRes = R.drawable.ic_share) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, target)
                }
                context.startActivity(Intent.createChooser(send, "分享链接"))
            }
            val openInBackground = Action("后台打开", iconRes = R.drawable.orig_tab_add) {
                BrowserSession.openDerived(
                    sourceTabId = BrowserSession.currentId,
                    url = target,
                    selectNew = false
                )
                (context as? cn.olfact.app.MainActivity)?.refreshBottomBar()
                Nav.toast("已在后台标签打开")
            }
            val copyText = Action("复制文本", iconRes = R.drawable.ic_copy) {
                copy(context, title?.takeIf { it.isNotBlank() } ?: target)
            }
            val externalOpen = Action("外部打开", iconRes = R.drawable.ic_browser) {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.onFailure { Nav.toast("没有可打开该链接的外部应用") }
            }
            val moreCommon = buildList {
                val activity = context as? ComponentActivity
                if (activity != null) {
                    if (AppSettings.get(K.AI_SUMMARY)) {
                        add(Action("AI 总结本页", iconRes = R.drawable.orig_m_ai) {
                            AiActions.openAssistant(activity, AiMode.SUMMARY)
                        })
                    }
                    if (AppSettings.get(K.AI_TRANSLATE)) {
                        add(Action("AI 翻译本页", iconRes = R.drawable.orig_m_ai) {
                            AiActions.openAssistant(activity, AiMode.TRANSLATE_PAGE)
                        })
                    }
                }
                onFind?.let { find ->
                    add(Action("页内查找", iconRes = R.drawable.ic_search) { find() })
                }
                add(Action("刷新", iconRes = R.drawable.orig_m_refresh) {
                    (Nav.current() as? BrowserFragment)?.reload()
                })
            }
            if (isImage) {
                // 原版 02 图片长按固定 7 项；新增/次要动作收进「更多」，避免菜单比原版长一截。
                out.add(Action("全屏查看", iconRes = R.drawable.ic_eye) { viewImage(context, target) })
                out.add(Action("保存图片", iconRes = R.drawable.ic_download) { download(context, target) })
                out.add(Action("看图模式", iconRes = R.drawable.ic_grid) { gallery(context, target) })
                out.add(copyLink)
                out.add(Action("识别二维码", iconRes = R.drawable.ic_qr) { recognizeQr(context, target) })
                out.add(Action("拦截网页元素", iconRes = R.drawable.ic_shield) { blockElement(context) })
                out.add(Action("拦截过滤网址", iconRes = R.drawable.ic_shield) { blockUrl(context, target) })
                out.add(Action("更多", iconRes = R.drawable.ic_more) {
                    showMoreSheet(
                        context, title,
                        listOf(openInBackgroundTab, bookmark, favorite, share) + moreCommon
                    )
                })
            } else {
                // 原版链接长按固定 7 项：新窗口打开 / 后台打开 / 复制链接 / 复制文本 /
                // 外部打开 / 拦截网页元素 / 拦截过滤网址。
                out.add(openInNewWindow)
                out.add(openInBackground)
                out.add(copyLink)
                out.add(copyText)
                out.add(externalOpen)
                out.add(Action("拦截网页元素", iconRes = R.drawable.ic_shield) { blockElement(context) })
                out.add(Action("拦截过滤网址", iconRes = R.drawable.ic_shield) { blockUrl(context, target) })
                out.add(Action("更多", iconRes = R.drawable.ic_more) {
                    showMoreSheet(
                        context, title,
                        listOf(
                            Action("下载", iconRes = R.drawable.ic_download) { download(context, target) },
                            bookmark,
                            favorite,
                            Action("查看源码", iconRes = R.drawable.ic_code) {
                                viewSource(context, target, title)
                            },
                            share
                        ) + moreCommon
                    )
                })
            }
        }
        return out
    }

    /** 「更多」二级菜单：底部 Sheet，不挤占原版固定的 7 项。 */
    private fun showMoreSheet(context: Context, title: String?, items: List<Action>) {
        if (items.isEmpty()) return
        val sheet = Sheet(context).title(title?.takeIf { it.isNotBlank() } ?: "更多操作")
        items.forEach { action ->
            sheet.addRow(ListRow(context).apply {
                this.title = action.label
                if (action.iconRes != 0) setIcon(action.iconRes)
                onRowClick = {
                    sheet.dismiss()
                    action.action()
                }
            })
        }
        sheet.show()
    }

    /**
     * 这次长按是不是图片：**优先按内核命中类型**判定（[BrowserView.lastLongPressTarget] 的
     * `isImage`，由 `hitTestResult.type == IMAGE_TYPE` 置位），URL 后缀只作链接兜底。
     *
     * 现代站点大量使用无后缀/CDN 改写地址（`/image?id=123`、`picsum.photos/200`），
     * 只看后缀会让图片菜单实际命中率很低（审计 P1-7）。命中结果按地址核对，
     * 避免把上一次长按（或别的标签）的结果误用到这次。
     */
    private fun isImageHit(url: String): Boolean {
        val hit = (ElementPicker.currentWebView() as? cn.olfact.web.browser.BrowserView)
            ?.lastLongPressTarget
        if (hit != null) {
            return resolveImageHit(
                pressedUrl = url,
                hitUrl = hit.url ?: hit.imageUrl,
                hitTargetIsImage = hit.isImage,
                urlLooksLikeImage = looksLikeImage(url)
            )
        }
        return looksLikeImage(url)
    }

    /** 目标 URL 是否指向图片（链接兜底：图片被链接包住、或非 BrowserView 的兜底渲染器）。 */
    private fun looksLikeImage(raw: String): Boolean {
        val path = raw.substringBefore('#').substringBefore('?').lowercase()
        return path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
            path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".bmp")
    }

    /** 取 host：先按 URI 解析，失败再退回 Uri（与 LongPressSheet/MainMenuSheet 的全仓口径一致）。 */
    private fun hostOf(url: String): String {
        val raw = url.trim()
        if (raw.isEmpty()) return ""
        return runCatching { java.net.URI(raw).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { android.net.Uri.parse(raw).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ""
    }

    /** 全屏查看（原版长按第 1 项）：单张图片进查看器。 */
    private fun viewImage(context: Context, url: String) {
        val referer = BrowserSession.current()?.url
        runCatching {
            context.startActivity(ImageViewerActivity.newIntent(context, url, referer))
        }.onFailure { Nav.toast("无法打开图片查看器") }
    }

    /**
     * 看图模式（原版长按第 3 项）：先问当前页要全部图片地址，再带「点中的那张」下标进查看器。
     *
     * 取不到页面图片列表（渲染器不在/脚本失败）时降级为单张全屏查看，不摆空入口。
     */
    private fun gallery(context: Context, url: String) {
        val referer = BrowserSession.current()?.url
        val web = ElementPicker.currentWebView()
        if (web == null) {
            viewImage(context, url)
            return
        }
        runCatching {
            web.evaluateJavascript(ImageViewerActivity.pageImagesJs()) { raw ->
                val images = ImageViewerActivity.parseImageList(raw)
                if (images.isEmpty()) {
                    viewImage(context, url)
                } else {
                    val index = images.indexOf(url).takeIf { it >= 0 } ?: 0
                    runCatching {
                        context.startActivity(
                            ImageViewerActivity.newGalleryIntent(context, images, index, referer)
                        )
                    }.onFailure { Nav.toast("无法打开图片查看器") }
                }
            }
        }.onFailure { viewImage(context, url) }
    }

    /** 查看源码（parity C12）：当前页 outerHTML 交给源码页展示。 */
    private fun viewSource(context: Context, url: String, title: String?) {
        val page = BrowserSession.current()?.url?.takeIf { it.startsWith("http") } ?: url
        runCatching {
            context.startActivity(SourceViewActivity.newIntent(context, page, title))
        }.onFailure { Nav.toast("无法打开源码页") }
    }

    /**
     * 拦截网页元素（原版长按第 6 项）：进入页面点选模式，选择器写入
     * `CosmeticRuleStore`（D 组实现），之后该站点加载时自动隐藏。
     */
    private fun blockElement(context: Context) {
        val web = ElementPicker.currentWebView()
        if (web == null) {
            Nav.toast("当前没有可点选的网页")
            return
        }
        val host = hostOf(BrowserSession.current()?.url.orEmpty())
        if (host.isBlank()) {
            Nav.toast("当前页面没有站点域名")
            return
        }
        ElementPicker.start(context, host, web)
    }

    /**
     * 拦截过滤网址（原版长按第 7 项）：把当前链接/域名加进手动黑名单
     * （`ManualFilterStore`，D 组实现），命中后请求直接 204。
     */
    private fun blockUrl(context: Context, target: String) {
        val host = hostOf(target).ifBlank { hostOf(BrowserSession.current()?.url.orEmpty()) }
        if (host.isBlank()) {
            Nav.toast("当前页面没有可拦截的网址")
            return
        }
        val suggested = if (looksLikeImage(target)) target else host
        cn.olfact.app.ui.common.Dialogs.input(
            context = context,
            title = "拦截过滤网址",
            initial = suggested,
            hint = "域名或 URL：example.com / *://*.example.com/ads/* / /adserver/",
            multiline = false
        ) { input ->
            val rule = input.trim()
            if (rule.isEmpty()) {
                Nav.toast("规则不能为空")
                return@input
            }
            val ctx = context.applicationContext
            val added = runCatching {
                cn.olfact.core.adblock.ManualFilterStore.add(ctx, rule)
            }.getOrDefault(false)
            if (!added) {
                Nav.toast("规则无效或已存在")
                return@input
            }
            // 立刻反馈：命中规则就重新加载当前页，让用户看到请求被拦下来的效果。
            Nav.toast("已加入拦截规则：$rule")
            (Nav.current() as? BrowserFragment)?.reload()
        }
    }

    /** 保存图片/下载共用：与页面内下载同一套 Cookie/UA/Referer 口径。 */
    private fun download(context: Context, raw: String) {
        AddDownloadSheet.show(context, initialUrl = raw) { u, name ->
            val page = BrowserSession.current()?.url.orEmpty()
            val center = cn.olfact.core.api.OlfactServices.downloads
            if (center == null) {
                Nav.toast("下载模块尚未就绪")
                return@show
            }
            // 登录态资源（网盘直链、需登录的图片/视频）少了 Cookie/UA/Referer 会 403
            // 或拿到登录页 HTML；两个入口保持同一份请求头。
            center.enqueue(
                url = u,
                name = name,
                pageUrl = page,
                referer = page,
                userAgent = BrowserDownloadMetadata.defaultUserAgent(context),
                headers = BrowserDownloadMetadata.headersFor(u)
            )
        }
    }

    /**
     * 识别二维码：下载图片字节（带上该 URL 的 WebView Cookie 与默认 UA）→ 本地 ZXing 解码。
     * 全程在 IO 线程，结果回到主线程：链接可直接打开，其它文本复制到剪贴板。
     */
    private fun recognizeQr(context: Context, imageUrl: String) {
        val activity = context as? ComponentActivity
        if (activity == null) {
            Nav.toast("当前页面无法识别二维码")
            return
        }
        Nav.toast("正在识别二维码…")
        activity.lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    decodeQr(imageUrl)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            }
            if (text.isNullOrBlank()) {
                Nav.toast("没有在这张图片里识别到二维码")
                return@launch
            }
            if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
                Dialogs.confirm(activity, "识别到链接", text, positiveLabel = "打开") {
                    Nav.openBrowser(text)
                }
            } else {
                copy(activity, text)
            }
        }
    }

    private fun decodeQr(imageUrl: String): String? {
        val bytes = fetchImageBytes(imageUrl) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_DECODE_SIDE || bounds.outHeight / sample > MAX_DECODE_SIDE) {
            sample *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        return try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            val binary = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
            )
            MultiFormatReader().decode(binary, hints).text
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** 取图片字节：上限 [MAX_IMAGE_BYTES]，避免长按一张巨图把内存打满。 */
    private fun fetchImageBytes(imageUrl: String): ByteArray? {
        val headers = buildMap {
            put("User-Agent", "Mozilla/5.0 (Linux; Android)")
            BrowserDownloadMetadata.cookieFor(imageUrl)?.let { put("Cookie", it) }
        }
        // 走 AppDns 感知的客户端：DoH 开启时不再被系统 DNS 污染拖垮。
        return DohAwareHttp.fetchBytes(
            url = imageUrl,
            headers = headers,
            timeoutMs = 10_000,
            maxBytes = MAX_IMAGE_BYTES,
        )
    }

    private fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", text))
        Nav.toast("已复制")
    }

    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_DECODE_SIDE = 1600
}

// 图片判定（resolveImageHit）在 LongPressImageHit.kt：纯逻辑单独成文件，便于离线单测。
