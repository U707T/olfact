package cn.olfact.app.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPlayerBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.cast.CastDialog
import cn.olfact.app.ui.settings.SettingsPageFragment
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.AnchoredMenu
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF
import cn.olfact.player.MediaKind
import cn.olfact.player.PlaybackQueue
import cn.olfact.player.PlaybackQueueItem
import cn.olfact.player.PlaybackSource
import cn.olfact.player.PlayerMath
import cn.olfact.player.PlaybackDownloadBlock
import cn.olfact.player.downloadBlock
import cn.olfact.player.toDownloadRequest

/**
 * 播放详情页（对照原版 6.82 截图 04）。
 *
 * 页面结构：顶部 240dp 播放预览 + 四个白色分区卡片
 * 「当前播放 / 选择操作 / 快速投屏 / 更多操作」。
 * 真正的播放器是 player 模块的 `VideoPlayerActivity`：本页只负责起播与详情操作，
 * 因此不在预览区伪造可拖动的进度条 / 全屏按钮。
 *
 * rc28：本页接入 [PlaybackQueue]——「上一个 / 下一个 / 列表 / 选集」都走同一份队列，
 * 从嗅探结果进来可以连续换片而不必退回嗅探面板（P0-4）。
 */
class PlayerFragment : Fragment(R.layout.fragment_player) {

    private var binding: FragmentPlayerBinding? = null

    // 当前播放的媒体（页内「上一个 / 下一个」会就地切换，不叠返回栈）。
    private var mediaUrl: String = ""
    private var mediaTitle: String = ""
    private var savedMediaType: MediaType? = null
    private var savedMimeType: String? = null
    private var sourceTabId: Long = -1L
    private var originPage: String = ""
    private var isPrivateSource: Boolean = false

    /** 播放列表：优先用调用方（嗅探结果/收藏）传进来的，否则按当前页/最近嗅探现建。 */
    private var queue: PlaybackQueue? = null

    private val currentTitle: String
        get() = mediaTitle.ifBlank { mediaUrl.substringAfterLast('/') }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val b = FragmentPlayerBinding.bind(view)
        binding = b
        readArguments()
        b.back.setOnClickListener { Nav.pop() }
        b.replayBox.setOnClickListener { startPlayback() }
        b.playPause.setOnClickListener { startPlayback() }
        // 预览区的全屏键 = 「竖屏全屏」：锁竖屏进播放器，不跟重力转横屏。
        b.fullscreen.setOnClickListener { startPlayback(forcePortrait = true) }
        rebuildContent()
        updateReplayLabel()
        // 从嗅探结果点进来就是「想马上看」：直接起播，不再让用户对着黑底圆钮再点一次
        // （UI 复核：中转页被误认为播放器黑屏）。只在本页首次创建时自动播一次。
        if (savedInstanceState == null && requireArguments().getBoolean(ARG_AUTOPLAY)) {
            requireArguments().putBoolean(ARG_AUTOPLAY, false)
            b.replayBox.post { if (binding === b && isAdded) startPlayback() }
        }
    }

    override fun onResume() {
        super.onResume()
        binding?.mediaCaption?.text = mediaCaptionText()
        updateReplayLabel()
    }

    /**
     * 预览区中心按钮的文案：有断点写「继续播放」，没有写「播放」。
     * 之前固定写「重新播放」，点下去却按断点续播，用户会以为没回到开头。
     */
    private fun updateReplayLabel() {
        val b = binding ?: return
        val resume = if (isPrivateSource) 0L else runCatching {
            cn.olfact.player.PlayerPrefs(requireContext()).positionOf(buildSource().resumeKey)
        }.getOrDefault(0L)
        val label = if (resume > 0L) "继续播放" else "播放"
        b.replayLabel.text = label
        b.playPause.contentDescription = label
    }

    private fun readArguments() {
        val args = requireArguments()
        mediaUrl = args.getString(ARG_URL).orEmpty()
        mediaTitle = args.getString(ARG_TITLE).orEmpty()
        savedMediaType = args.getString(ARG_MEDIA_TYPE)?.let { raw ->
            runCatching { MediaType.valueOf(raw) }.getOrNull()
        }
        savedMimeType = args.getString(ARG_MIME_TYPE)
        sourceTabId = args.getLong(ARG_TAB, -1L)
        originPage = args.getString(ARG_PAGE).orEmpty()
        isPrivateSource = args.getBoolean(ARG_PRIVATE)
        @Suppress("DEPRECATION")
        queue = args.getSerializable(ARG_QUEUE) as? PlaybackQueue
    }

    /** 「上一个 / 下一个」换片后同步 arguments，进程被杀重建时仍停在新片。 */
    private fun writeArguments() {
        // 直接改已有 Bundle：Fragment 加入返回栈后再 setArguments 可能抛
        // IllegalStateException（state already saved），而 Bundle 本身是可变的。
        val args = arguments ?: Bundle().also { runCatching { arguments = it } }
        args.apply {
            putString(ARG_URL, mediaUrl)
            putString(ARG_TITLE, mediaTitle)
            putString(ARG_MEDIA_TYPE, savedMediaType?.name)
            putString(ARG_MIME_TYPE, savedMimeType)
            putString(ARG_PAGE, originPage)
            putBoolean(ARG_PRIVATE, isPrivateSource)
            @Suppress("DEPRECATION")
            putSerializable(ARG_QUEUE, queue)
        }
    }

    private fun sniffedItem(url: String = mediaUrl): MediaItem? =
        sourceTabId.takeIf { it > 0L && AppSettings.get(K.SNIFF_ENABLED) }
            ?.let { SnifferFeed.find(it, originPage, url) }

    // ---------------- 播放列表 ----------------

    /**
     * 取当前队列并把下标对齐到 [mediaUrl]。
     *
     * 队列来源：调用方传入（嗅探结果整页 / 收藏列表）> 当前页嗅探结果 > 最近嗅探。
     * 当前媒体不在队列里时把它补进队列，保证「上一个/下一个」永远有确定语义。
     */
    private fun ensureQueue(): PlaybackQueue {
        val existing = queue
        if (existing != null && !existing.isEmpty) {
            val relocated = existing.select(existing.indexOf(mediaUrl)) ?: existing
            val synced = if (relocated.current?.url == mediaUrl) {
                relocated
            } else {
                PlaybackQueue.of(relocated.items + PlaybackQueueItem(url = mediaUrl), mediaUrl)
            }
            queue = synced
            return synced
        }
        val built = buildQueueFromSources()
        queue = built
        return built
    }

    private fun buildQueueFromSources(): PlaybackQueue {
        val fromPage = if (sourceTabId > 0L && originPage.isNotBlank()) {
            // 按嗅探顺序（最早在前）排，符合「第 1 集 → 第 2 集」的直觉。
            siblings().asReversed().map { it.toSnifferQueueItem(isPrivateSource) }
        } else {
            emptyList()
        }
        val items = fromPage.ifEmpty {
            SnifferFeed.recentEntries(PlaybackQueue.MAX_ITEMS).map { it.toMediaItem() }
                .filter { SnifferUi.isPlayable(it) }.map { it.toSnifferQueueItem(isPrivateSource) }
        }
        return PlaybackQueue.of(items, mediaUrl)
    }

    /** 同一页面嗅探到的媒体（原版「选集」的数据源）。 */
    private fun siblings(): List<MediaItem> {
        if (sourceTabId <= 0L || originPage.isBlank()) return emptyList()
        return SnifferFeed.forPage(sourceTabId, originPage).filter { SnifferUi.isPlayable(it) }
    }

    private fun applyQueue(target: PlaybackQueue) {
        val item = target.current ?: return
        mediaUrl = item.url
        mediaTitle = item.title.orEmpty()
        savedMediaType = when (MediaKind.fromWire(item.kindWire)) {
            MediaKind.HLS -> MediaType.HLS
            MediaKind.DASH -> MediaType.DASH
            MediaKind.PROGRESSIVE -> MediaType.MP4
            MediaKind.UNKNOWN -> MediaType.fromUrl(item.url).takeIf { it != MediaType.OTHER }
        }
        savedMimeType = item.mimeType
        originPage = item.pageUrl.orEmpty()
        isPrivateSource = item.isPrivate
        queue = target
        writeArguments()
        rebuildContent()
        (binding?.content?.parent as? View)?.scrollTo(0, 0)
    }

    // ---------------- 起播 ----------------

    /**
     * 起播交给 player 模块的 Media3 播放器（独立 Activity，支持 PiP / 倍速 / 断点续播）。
     * 播放参数统一从设置构造（[PlayerSettings.buildOptions]），外部播放器由 [PlayerLauncher] 兜底。
     */
    private fun startPlayback(forcePortrait: Boolean = false) {
        if (mediaUrl.isBlank()) return
        val source = buildSource()
        val ctx = requireContext()
        val plan = ensureQueue().replaceCurrent(PlaybackQueueItem.of(source))
        val options = PlayerSettings.buildOptions(
            context = ctx,
            queue = plan,
            forcePortrait = forcePortrait,
        )
        PlayerLauncher.start(ctx, source, options)
    }

    private fun buildSource(): PlaybackSource {
        val sniffed = sniffedItem()
        // 最近嗅探条目本身不持久化请求头；播放时从本进程内存旁路表补齐 Cookie/Authorization，
        // 否则从「最近」直接起播会员 m3u8 会 403。
        val item = queue?.current?.takeIf { it.url == mediaUrl }
        val liveHeaders = LinkedHashMap(item?.headers.orEmpty())
        liveHeaders.putAll(SnifferFeed.headersFor(mediaUrl))
        sniffed?.headers?.let { liveHeaders.putAll(it) }
        val request = mediaDownloadContext(
            sniffed?.pageUrl ?: item?.pageUrl,
            originPage,
            liveHeaders,
            sniffed?.mimeType ?: savedMimeType
        )
        val mediaType = sniffed?.type ?: savedMediaType
        return PlaybackSource(
            url = mediaUrl,
            kind = when (mediaType) {
                MediaType.HLS -> MediaKind.HLS
                MediaType.DASH -> MediaKind.DASH
                else -> MediaKind.detect(mediaUrl, request.mimeType)
            },
            title = currentTitle.ifBlank { null },
            pageUrl = request.pageUrl.ifBlank { null },
            pageTitle = sniffed?.pageTitle ?: item?.pageTitle,
            mimeType = request.mimeType,
            referer = request.referer.ifBlank { null },
            headers = request.headers,
            live = item?.live == true,
            isPrivate = isPrivateSource || item?.isPrivate == true
        )
    }

    // ---------------- 页面构建 ----------------

    private fun rebuildContent() {
        val b = binding ?: return
        b.content.removeAllViews()
        b.content.addView(buildCurrentCard())
        b.content.addView(buildSectionCard("选择操作", selectionActions()))
        b.content.addView(buildSectionCard("快速投屏", castActions()))
        b.content.addView(buildSectionCard("更多操作", moreActions()))
        b.mediaCaption.text = mediaCaptionText()
    }

    /** 预览区底部的真实信息：类型 · 队列位置 · 大小 · 上次看到的位置（没有就不占位）。 */
    private fun mediaCaptionText(): String {
        val sniffed = sniffedItem()
        val type = sniffed?.type ?: savedMediaType ?: MediaType.fromUrl(mediaUrl)
        val kind = when (type) {
            MediaType.HLS -> "HLS"
            MediaType.MP4 -> "MP4"
            MediaType.DASH -> "DASH"
            MediaType.AUDIO -> "音频"
            else -> "媒体"
        }
        val parts = mutableListOf(kind)
        ensureQueue().positionLabel?.let { parts += "第 $it 条" }
        sniffed?.contentLength?.takeIf { it > 0L }?.let { parts += formatSize(it) }
        if (!isPrivateSource) runCatching {
            cn.olfact.player.PlayerPrefs(requireContext()).positionOf(buildSource().resumeKey)
        }.getOrDefault(0L).takeIf { it > 0L }?.let {
            parts += "上次看到 " + PlayerMath.formatDuration(it)
        }
        return parts.joinToString(" · ")
    }

    /**
     * 「当前播放」卡片（原版是 ExpandableLayout）：标题行可展开查看真实媒体信息，
     * 下面四列是 上一个 / 下一个 / 列表 / 竖屏全屏。
     */
    private fun buildCurrentCard(): View {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.media_bg_card)
            setPadding(0, 0, 0, dp(R.dimen.media_card_bottom_padding))
        }

        val infoPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(R.dimen.media_section_header_start), 0, dp(R.dimen.media_section_header_end), dp(2f))
            visibility = View.GONE
        }
        mediaInfoRows().forEach { (label, value) ->
            infoPanel.addView(TextView(ctx).apply {
                text = "$label：$value"
                setTextSize(TypedValue.COMPLEX_UNIT_PX, dimenPx(R.dimen.media_op_label))
                setTextColor(color(R.color.media_text_secondary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setLineSpacing(dp(2f).toFloat(), 1f)
            })
        }

        // 「当前播放」默认**折叠**（infoPanel GONE），所以箭头初值是朝右（0°）；
        // 之前复用带默认 90° 的 sectionArrow()，首屏就显示「已展开」的朝下箭头，
        // 第一次点展开箭头原地不动（AUD-08）。
        val arrow = sectionArrow(expanded = false)
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(R.dimen.media_section_header_height)
            isClickable = true
            foreground = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            setPadding(dp(R.dimen.media_section_header_start), 0, dp(6f), 0)
            setOnClickListener {
                val expand = infoPanel.visibility != View.VISIBLE
                infoPanel.visibility = if (expand) View.VISIBLE else View.GONE
                arrow.animate().rotation(if (expand) 90f else 0f).setDuration(150L).start()
            }
        }
        header.addView(TextView(ctx).apply {
            text = "当前播放：$currentTitle"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, dimenPx(R.dimen.media_section_title))
            setTextColor(color(R.color.media_text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(arrow, LinearLayout.LayoutParams(
            dp(R.dimen.media_section_arrow), dp(R.dimen.media_section_arrow)
        ))

        card.addView(header)
        card.addView(infoPanel)
        card.addView(actionRow(
            listOf(
                Action(R.drawable.ic_chevron_right, "上一个", mirrored = true) { previousMedia() },
                Action(R.drawable.ic_chevron_right, "下一个") { nextMedia() },
                Action(R.drawable.ic_list, "列表") { showPlaylist() },
                Action(R.drawable.media_ic_fullscreen, "竖屏全屏") { startPlayback(forcePortrait = true) }
            )
        ))
        return withCardMargin(card)
    }

    /** 真实媒体信息（原版展开区是 视频格式 / 音频格式 / 视频地址，这里按本应用实际字段给）。 */
    private fun mediaInfoRows(): List<Pair<String, String>> {
        val sniffed = sniffedItem()
        val type = sniffed?.type ?: savedMediaType ?: MediaType.fromUrl(mediaUrl)
        val kindLabel = when (type) {
            MediaType.HLS -> "HLS"
            MediaType.MP4 -> "MP4"
            MediaType.DASH -> "DASH"
            MediaType.AUDIO -> "音频"
            else -> "媒体"
        }
        val mime = sniffed?.mimeType ?: savedMimeType
        val rows = mutableListOf<Pair<String, String>>()
        rows += "视频格式" to if (mime.isNullOrBlank()) kindLabel else "$kindLabel · $mime"
        sniffed?.contentLength?.takeIf { it > 0L }?.let { rows += "文件大小" to formatSize(it) }
        sniffed?.durationMs?.takeIf { it > 0L }?.let {
            rows += "视频时长" to PlayerMath.formatDuration(it)
        }
        rows += "视频地址" to mediaUrl
        ensureQueue().positionLabel?.let { rows += "播放列表" to "第 $it 条" }
        if (originPage.isNotBlank() && !isPrivateSource) rows += "来源页" to originPage
        return rows
    }

    /** 选择操作：收藏 / 下载 / 嗅探 / 复制（原版四列，全部有真实动作）。 */
    private fun selectionActions(): List<Action> = listOf(
        Action(R.drawable.ic_star, "收藏") {
            val sniffed = sniffedItem()
            val inferredType = sniffed?.type ?: savedMediaType ?: MediaType.fromUrl(mediaUrl)
            val mediaType = inferredType.takeIf { it != MediaType.OTHER }?.name
            val result = FavoriteStore.saveOrEnrich(
                requireContext(), currentTitle, mediaUrl,
                sourcePage = if (isPrivateSource) null else originPage,
                mediaType = mediaType,
                mimeType = sniffed?.mimeType ?: savedMimeType
            )
            Nav.toast(when (result) {
                FavoriteStore.SaveResult.ADDED -> "已收藏"
                FavoriteStore.SaveResult.UPDATED -> "已补全收藏信息"
                FavoriteStore.SaveResult.UNCHANGED -> "已经在收藏里了"
            })
        },
        Action(R.drawable.ic_download, "下载") { downloadCurrent() },
        Action(R.drawable.ic_globe, "嗅探") {
            SnifferSheet.show(requireActivity())
        },
        Action(R.drawable.ic_copy, "复制") { copyMediaUrl() }
    )

    /**
     * 快速投屏。
     *
     * rc28 起内置了最小可用的 DLNA/UPnP 协议栈（[CastDialog]：SSDP 发现 MediaRenderer +
     * AVTransport SetAVTransportURI/Play 投直链），其余动作仍是把来源页 / 直链交给系统
     * 已安装的投屏或播放应用。电视端拿不到手机端的 Cookie/Referer，防盗链地址可能无画面，
     * 失败原因会在弹层里明确说明，不静默。
     */
    private fun castActions(): List<Action> = listOf(
        Action(R.drawable.media_ic_cast, "网页投屏") {
            val page = originPage.takeIf { it.isNotBlank() }
            if (page == null) Nav.toast("没有可投屏的来源页") else sendToOtherApp(page, "text/html")
        },
        Action(R.drawable.media_ic_cast, "DLNA 投屏") {
            CastDialog.show(
                requireActivity(),
                mediaUrl = mediaUrl,
                title = currentTitle.ifBlank { null },
                mimeType = mediaMimeType()
            )
        },
        Action(R.drawable.media_ic_cast, "投屏直链") {
            sendToOtherApp(mediaUrl, mediaMimeType())
        },
        Action(R.drawable.ic_copy, "复制直链") { copyMediaUrl() },
        Action(R.drawable.media_ic_more_grid, "投屏说明") { showCastNotice() }
    )

    /** 更多操作：片头片尾 / 播放器 / 定时停止 / 更多功能（与截图 04 一致）。 */
    private fun moreActions(): List<Action> = listOf(
        Action(R.drawable.ic_clock, "片头片尾") { showSkipPointsDialog() },
        Action(R.drawable.ic_play, "播放器") {
            Nav.push(SettingsPageFragment.newInstance("sniffer"))
        },
        Action(R.drawable.ic_clock, "定时停止") { showSleepTimerDialog() },
        Action(R.drawable.media_ic_more_grid, "更多功能") { anchor ->
            AnchoredMenu.show(
                anchor,
                listOf("选集", "默认倍速", "用外部播放器打开", "复制媒体地址", "返回来源页", "我的收藏")
            ) { index ->
                when (index) {
                    0 -> showEpisodePicker()
                    1 -> speedDialog()
                    2 -> openExternalPlayer()
                    3 -> copyMediaUrl()
                    4 -> openSourcePage()
                    // 收藏页此前没有入口（死代码），这里补上：面板叠在播放页之上。
                    5 -> Nav.pushOverlay(FavoritesFragment())
                }
            }
        }
    )

    // ---------------- 分区卡片 / 四列操作 ----------------

    private data class Action(
        val icon: Int,
        val label: String,
        /** 左箭头图标是同一个 chevron 水平翻转（原版 ic_action_last_blue）。 */
        val mirrored: Boolean = false,
        val onClick: (View) -> Unit
    )

    private fun buildSectionCard(title: String, actions: List<Action>): View {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.media_bg_card)
            setPadding(0, 0, 0, dp(R.dimen.media_card_bottom_padding))
        }
        val grid = actionRow(actions)
        val arrow = sectionArrow()
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(R.dimen.media_section_header_height)
            isClickable = true
            foreground = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            setPadding(dp(R.dimen.media_section_header_start), 0, dp(6f), 0)
            setOnClickListener {
                val expand = grid.visibility != View.VISIBLE
                grid.visibility = if (expand) View.VISIBLE else View.GONE
                arrow.animate().rotation(if (expand) 90f else 0f).setDuration(150L).start()
            }
        }
        header.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_PX, dimenPx(R.dimen.media_section_title))
            setTextColor(color(R.color.media_text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(arrow, LinearLayout.LayoutParams(
            dp(R.dimen.media_section_arrow), dp(R.dimen.media_section_arrow)
        ))
        card.addView(header)
        card.addView(grid)
        return withCardMargin(card)
    }

    /**
     * 分区折叠箭头：`ic_chevron_right` 旋转 90° = 朝下（展开态）。
     *
     * [expanded] 必须与内容区的初始可见性一致，否则首屏箭头方向与内容状态相反（AUD-08）。
     */
    private fun sectionArrow(expanded: Boolean = true): ImageView = ImageView(requireContext()).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = ContextCompat.getColorStateList(requireContext(), R.color.media_text_hint)
        rotation = if (expanded) 90f else 0f
        scaleType = ImageView.ScaleType.FIT_CENTER
        // 折叠指示是装饰：展开/收起由标题行本身的可点区域承担，读屏不需要单独念一次。
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun actionRow(actions: List<Action>): LinearLayout {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        actions.forEach { action ->
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                foreground = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
                setPadding(0, dp(R.dimen.media_op_item_vertical), 0, dp(R.dimen.media_op_item_vertical))
            }
            item.addView(ImageView(ctx).apply {
                setImageResource(action.icon)
                imageTintList = ContextCompat.getColorStateList(ctx, R.color.media_text_primary)
                if (action.mirrored) scaleX = -1f
                layoutParams = LinearLayout.LayoutParams(
                    dp(R.dimen.media_op_icon), dp(R.dimen.media_op_icon)
                ).apply { topMargin = dp(R.dimen.media_op_icon_top) }
            })
            item.addView(TextView(ctx).apply {
                text = action.label
                setTextSize(TypedValue.COMPLEX_UNIT_PX, dimenPx(R.dimen.media_op_label))
                setTextColor(color(R.color.media_text_primary))
                gravity = Gravity.CENTER
                maxLines = 1
                // 系统大字号下「竖屏全屏」这类 4 字标签会被硬裁，补省略号而不是截断（打磨项）。
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(R.dimen.media_op_label_top)
                    bottomMargin = dp(R.dimen.media_op_label_bottom)
                }
            })
            item.setOnClickListener { action.onClick(it) }
            row.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return row
    }

    private fun withCardMargin(card: View): View {
        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(R.dimen.media_card_gap) }
        return card
    }

    // ---------------- 具体动作 ----------------

    private fun previousMedia() = stepMedia(-1)

    private fun nextMedia() = stepMedia(1)

    /** 队列内前后切换（原版 上一个/下一个 的语义）：不重开页面、不叠返回栈。 */
    private fun stepMedia(delta: Int) {
        val current = ensureQueue()
        if (!PlayerMath.queueAvailable(current.size)) {
            Nav.toast("播放列表里只有这一条")
            return
        }
        val target = if (delta > 0) current.next(loop = false) else current.previous(loop = false)
        if (target == null) {
            Nav.toast(if (delta > 0) "已经是最后一个视频" else "已经是第一个视频")
            return
        }
        applyQueue(target)
        Nav.toast("已切换：$currentTitle")
        // 换片后直接起播：以前只换标题/信息，用户以为「上一个/下一个」坏了（UI 复核）。
        startPlayback()
    }

    /** 「列表」：看整个播放列表并直接换片（嗅探结果 / 最近嗅探）。 */
    private fun showPlaylist() {
        val activity = activity ?: return
        val current = ensureQueue()
        if (current.size <= 1) {
            Nav.toast("播放列表里只有这一条；从嗅探结果进入会自动带上整页列表")
            return
        }
        val sheet = Sheet(activity).title("播放列表")
        sheet.subtitle("共 ${current.size} 条 · 当前第 ${current.index + 1} 条")
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        current.items.forEachIndexed { index, item ->
            column.addView(ListRow(activity).apply {
                title = (if (index == current.index) "▶ " else "") + (index + 1) + ". " + item.displayTitle
                subtitle = item.url
                showChevron(index != current.index)
                onRowClick = {
                    if (index != current.index) {
                        current.select(index)?.let { target ->
                            sheet.dismiss()
                            applyQueue(target)
                            startPlayback()
                        }
                    } else {
                        sheet.dismiss()
                    }
                }
            })
        }
        // 从收藏导入：把收藏当成「一季」来连播。
        column.addView(ListRow(activity).apply {
            title = "从收藏导入播放列表"
            subtitle = "当前收藏 ${FavoriteStore.items.size} 条"
            onRowClick = {
                val favorites = FavoriteStore.items.map {
                    PlaybackQueueItem(
                        url = it.url,
                        title = it.title,
                        kindWire = wireNameOf(it.mediaType),
                        mimeType = it.mimeType,
                        pageUrl = it.sourcePage,
                        referer = it.sourcePage,
                        isPrivate = isPrivateSource,
                    )
                }
                if (favorites.isEmpty()) {
                    Nav.toast("还没有收藏的媒体")
                } else {
                    val imported = PlaybackQueue.of(favorites, mediaUrl).replaceCurrent(PlaybackQueueItem.of(buildSource()))
                    sheet.dismiss()
                    applyQueue(imported)
                    Nav.toast("已从收藏导入 ${imported.size} 条")
                }
            }
        })
        sheet.add(android.widget.ScrollView(activity).apply { addView(column) })
        sheet.show()
    }

    /** 「选集」：同一页面嗅探到的全部媒体，按嗅探顺序列出直接跳转。 */
    private fun showEpisodePicker() {
        val items = siblings()
        if (items.size <= 1) {
            Nav.toast("当前页面只嗅探到这一条")
            return
        }
        val ordered = items.asReversed()
        val labels = ordered.mapIndexed { index, item ->
            "${index + 1}. " + (item.title?.takeIf { it.isNotBlank() }
                ?: item.url.substringBefore('?').substringAfterLast('/'))
        }
        Dialogs.choose(requireContext(), "选集", labels, -1) { index ->
            val picked = ordered.getOrNull(index)
            if (picked != null) {
                val target = PlaybackQueue.of(
                    ordered.map { it.toSnifferQueueItem(isPrivateSource) },
                    picked.url
                )
                queue = target
                applyQueue(target)
                startPlayback()
            }
        }
    }

    private fun showCastNotice() {
        AlertDialog.Builder(requireContext())
            .setTitle("快速投屏")
            .setMessage(
                "olfact 内置最小可用的 DLNA/UPnP（MediaRenderer）投屏：点「DLNA 投屏」会搜索同一 Wi-Fi 下的电视/盒子。\n\n" +
                    "限制：\n" +
                    "· 只能投 http/https 直链，电视端拿不到手机端的 Cookie/Referer，防盗链地址可能无画面；\n" +
                    "· HLS(m3u8) 能否播放取决于电视解码能力；\n" +
                    "· 网页投屏 / 投屏直链仍交给系统里已安装的 Cast 或浏览器投屏应用；\n" +
                    "· 复制直链 —— 粘贴到你自己的投屏/播放应用里。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun downloadCurrent() {
        if (mediaUrl.isBlank()) return
        // 媒体直链可能带 Cookie / Authorization / 专用 UA；和嗅探面板一样透传完整元数据。
        val center = OlfactServices.downloads ?: run {
            Nav.toast("下载模块尚未就绪")
            return
        }
        val source = buildSource()
        when (source.downloadBlock()) {
            PlaybackDownloadBlock.LIVE -> { Nav.toast("暂不支持下载直播流"); return }
            PlaybackDownloadBlock.NO_URL -> return
            null -> Unit
        }
        val request = source.toDownloadRequest()
        runCatching {
            center.enqueue(
                url = request.url,
                name = request.name,
                pageUrl = request.pageUrl,
                referer = request.referer,
                userAgent = request.userAgent,
                mimeType = request.mimeType,
                headers = request.headers
            )
        }.onFailure { Nav.toast("下载任务创建失败：${it.message.orEmpty()}") }
    }

    private fun copyMediaUrl() {
        if (mediaUrl.isBlank()) return
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", mediaUrl))
        Nav.toast("已复制媒体地址")
    }

    private fun mediaMimeType(): String {
        val sniffedMime = sniffedItem()?.mimeType ?: savedMimeType
        if (!sniffedMime.isNullOrBlank()) return sniffedMime
        val ext = Uri.parse(mediaUrl).lastPathSegment?.substringAfterLast('.')?.lowercase().orEmpty()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/*"
    }

    /** 把地址交给系统里能处理它的应用（投屏/网盘/外部播放器），由用户选择目标应用。 */
    private fun sendToOtherApp(url: String, mime: String) {
        if (url.isBlank()) {
            Nav.toast("没有可发送的地址")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "选择投屏应用")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(chooser) }
            .onFailure { Nav.toast("没有能打开该地址的应用") }
    }

    private fun openExternalPlayer() {
        val ctx = requireContext()
        val source = buildSource()
        // 外部播放器拿不到本页 Cookie/Referer，先说明再拉起，避免被误认为播放器坏了。
        if (source.hasHeadersExternalPlayersCannotInherit) {
            Nav.toast("外部播放器无法继承本页 Cookie/Referer，可能仍无法播放")
        }
        if (!cn.olfact.player.external.FallbackPlayer.open(ctx, source)) {
            Nav.toast("没有找到可用的外部播放器")
        }
    }

    private fun openSourcePage() {
        val source = originPage.takeIf { it.isNotBlank() } ?: run {
            Nav.toast("没有来源页")
            return
        }
        val tab = if (isPrivateSource) {
            cn.olfact.app.data.BrowserSession.open(source, incognito = true)
        } else {
            cn.olfact.app.data.BrowserSession.openOrReuseBlank(source)
        }
        Nav.root(cn.olfact.app.ui.browser.BrowserFragment.newInstance(tab.id))
        Nav.toast("已返回来源页，可重新嗅探媒体")
    }

    // ---------------- 更多操作弹窗 ----------------

    /** 片头片尾：设置进入播放后「片头/片尾」按钮跳转的秒数（写共享设置，设置页同步可见）。 */
    private fun showSkipPointsDialog() {
        val ctx = requireContext()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        fun field(initial: Int): EditText = EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(if (initial > 0) initial.toString() else "")
            hint = "0 表示不显示跳片头/片尾按钮"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        container.addView(TextView(ctx).apply { text = "片头秒数"; labelStyle() })
        val intro = field(PlaybackBehaviorPrefs.introSeconds(ctx))
        container.addView(intro)
        container.addView(TextView(ctx).apply {
            text = "片尾秒数（剩余不足时出现「片尾」按钮）"
            labelStyle()
            setPadding(0, dp(12f), 0, 0)
        })
        val outro = field(PlaybackBehaviorPrefs.outroSeconds(ctx))
        container.addView(outro)

        AlertDialog.Builder(ctx)
            .setTitle("片头片尾")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val introSec = intro.text.toString().toIntOrNull()?.coerceIn(0, 600) ?: 0
                val outroSec = outro.text.toString().toIntOrNull()?.coerceIn(0, 600) ?: 0
                PlaybackBehaviorPrefs.setSkipPoints(ctx, introSec, outroSec)
                Nav.toast(
                    if (introSec == 0 && outroSec == 0) "已关闭片头片尾跳过"
                    else "片头 ${introSec}s · 片尾 ${outroSec}s"
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 定时停止：下一次起播 N 分钟后自动暂停（由 player 模块执行）。 */
    private fun showSleepTimerDialog() {
        val ctx = requireContext()
        val labels = listOf("不定时", "15 分钟", "30 分钟", "45 分钟", "60 分钟", "90 分钟")
        val minutes = listOf(0, 15, 30, 45, 60, 90)
        val current = PlaybackBehaviorPrefs.sleepMinutes(ctx)
        val checked = minutes.indexOf(current).coerceAtLeast(0)
        Dialogs.choose(ctx, "定时停止", labels, checked) { index ->
            val picked = minutes[index]
            PlaybackBehaviorPrefs.setSleepMinutes(ctx, picked)
            Nav.toast(
                if (picked == 0) "已取消定时停止"
                else "下次起播后 $picked 分钟自动暂停（当前播放需重开才生效）"
            )
        }
    }

    private fun speedDialog() {
        val options = listOf("0.75x", "1.0x", "1.25x", "1.5x", "2.0x")
        val current = AppSettings.get(K.PLAYER_SPEED).toFloatOrNull() ?: 1f
        // 默认选中当前倍速，而不是永远停在 1.0x。
        val checked = options.indexOfFirst {
            kotlin.math.abs(it.removeSuffix("x").toFloatOrNull()?.minus(current) ?: 9f) < 0.01f
        }.coerceAtLeast(0)
        Dialogs.choose(requireContext(), "播放速度", options, checked) { index ->
            AppSettings.set(K.PLAYER_SPEED, options[index].removeSuffix("x"))
            Nav.toast("默认倍速：${options[index]}")
        }
    }

    // ---------------- 小工具 ----------------

    /** 收藏里存的是 MediaType 名（HLS/MP4…），转成 player 模块的 wire 值。 */
    private fun wireNameOf(mediaType: String?): String = when (
        runCatching { MediaType.valueOf(mediaType.orEmpty()) }.getOrNull()
    ) {
        MediaType.HLS -> MediaKind.HLS.wireName
        MediaType.DASH -> MediaKind.DASH.wireName
        MediaType.MP4, MediaType.AUDIO -> MediaKind.PROGRESSIVE.wireName
        else -> MediaKind.UNKNOWN.wireName
    }

    private fun TextView.labelStyle() {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(color(R.color.media_text_secondary))
        setPadding(0, dp(8f), 0, dp(2f))
    }

    private fun color(resId: Int) = ContextCompat.getColor(requireContext(), resId)

    private fun dimenPx(resId: Int): Float = resources.getDimension(resId)

    private fun dp(valueResId: Int): Int = dimenPx(valueResId).toInt()

    private fun dp(value: Float): Int = requireContext().dpF(value)

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return String.format(java.util.Locale.getDefault(), "%.1f %s", v, units[i])
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_URL = "url"
        private const val ARG_TITLE = "title"
        private const val ARG_TAB = "sourceTab"
        private const val ARG_PAGE = "sourcePage"
        private const val ARG_PRIVATE = "privateSource"
        private const val ARG_MEDIA_TYPE = "favoriteMediaType"
        private const val ARG_MIME_TYPE = "favoriteMimeType"
        private const val ARG_QUEUE = "playbackQueue"

        /** true = 进页面就起播（从嗅探结果直接点播放时用）。 */
        private const val ARG_AUTOPLAY = "autoPlay"

        fun newInstance(
            url: String,
            title: String,
            tabId: Long = -1L,
            pageUrl: String? = null,
            isPrivate: Boolean = false,
            mediaType: String? = null,
            mimeType: String? = null,
            queue: PlaybackQueue? = null,
            autoPlay: Boolean = false,
        ) = PlayerFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_URL, url)
                putString(ARG_TITLE, title)
                putLong(ARG_TAB, tabId)
                putString(ARG_PAGE, pageUrl)
                putBoolean(ARG_PRIVATE, isPrivate)
                putString(ARG_MEDIA_TYPE, mediaType)
                putString(ARG_MIME_TYPE, mimeType)
                @Suppress("DEPRECATION")
                putSerializable(ARG_QUEUE, queue)
                putBoolean(ARG_AUTOPLAY, autoPlay)
            }
        }
    }
}
