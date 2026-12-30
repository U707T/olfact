package cn.olfact.app.ui.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import cn.olfact.ai.summarize.ReadabilityExtractor
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.nav.Nav
import cn.olfact.app.tts.ReadAloudController
import cn.olfact.app.tts.ReadAloudText
import cn.olfact.app.ui.browser.BrowserDownloadMetadata
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.api.SettingsKey
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.roundedBg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import kotlin.coroutines.resume

/**
 * 阅读模式（rc28 Wave-2 W1，parity matrix C9 / P1-2）。
 *
 * 入口：[newIntent] 带 `url` / `title` / `html` 三样；`html` 是当前页的 `outerHTML`
 * （"查看源码"的同一口径，带登录态与动态 DOM），没有 `html` 时：
 * 1. 先问当前活着的渲染器要 DOM（[ActiveSurface]），
 * 2. 渲染器不在（外部冷启动 / 页面已关）才按 URL 重新 HTTP GET（限时、限体积、按 meta charset 解码）。
 *
 * 抽取用 [ReadabilityExtractor]，重排为「标题 + 段落」的可读页，支持：
 * - 字号三档（[ReaderFontSize]）、背景亮/暗两档（[ReaderTheme]）——独立于全站夜间模式；
 * - 阅读进度百分比（[ReaderProgress]，滚动时实时更新）；
 * - 「朗读全文 / 停止朗读」与暂停/继续（[ReadAloudController]），逐段高亮当前朗读段；
 * - 选中文字后的浮动菜单「朗读」，可只读选中内容。
 *
 * 抽取失败**明确提示**「本页无法进入阅读模式」并给返回入口，不静默跳转、不显示空白页。
 */
class ReaderActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(cn.olfact.app.ui.common.FontScale.wrap(newBase))
    }

    // ---------------- 视图 ----------------
    private lateinit var rootView: FrameLayout
    private lateinit var contentColumn: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var topBar: LinearLayout
    private lateinit var headerTitle: TextView
    private lateinit var progressLabel: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var bottomBar: LinearLayout
    private lateinit var statusCard: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusAction: TextView
    private lateinit var loadingBar: ProgressBar
    private lateinit var fontButton: TextView
    /** 当前字号文案（夹在 A-/A+ 中间，不可点）。 */
    private var fontValueButton: TextView? = null
    private lateinit var themeButton: TextView
    private lateinit var speedButton: TextView
    private lateinit var pauseButton: TextView
    private lateinit var readButton: TextView
    private var titleView: TextView? = null
    private var metaView: TextView? = null
    private val paragraphViews = ArrayList<TextView>()

    // ---------------- 状态 ----------------
    private var fontSize = ReaderFontSize.NORMAL
    private var theme = ReaderTheme.LIGHT
    private var speed = ReadAloudText.DEFAULT_SPEED
    private var paragraphs: List<String> = emptyList()
    private var articleTitle = ""
    /** 站点名（`statsLabel` 的第二行信息），重建时一起恢复。 */
    private var siteName: String? = null
    private var pageUrl = ""
    private var givenTitle: String? = null
    private var autoRead = false
    private var activeParagraph = -1
    private var selectionReadMode = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var readAloud: ReadAloudController

    override fun onCreate(savedInstanceState: Bundle?) {
        cn.olfact.app.ui.theme.ThemePalette.apply(this)
        super.onCreate(savedInstanceState)
        pageUrl = intent?.getStringExtra(EXTRA_URL).orEmpty()
        givenTitle = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
        autoRead = intent?.getBooleanExtra(EXTRA_AUTOREAD, false) == true
        articleTitle = ReaderTexts.titleOrFallback(givenTitle)
        fontSize = ReaderFontSize.fromIndex(readSetting(KEY_FONT_SIZE, fontSize.ordinal))
        theme = ReaderTheme.fromName(readSetting(KEY_THEME, theme.storeName()))
        speed = ReadAloudText.parseSpeed(readSetting(KEY_TTS_SPEED, ReadAloudText.storeSpeed(ReadAloudText.DEFAULT_SPEED)))

        // targetSdk 35+ 强制 edge-to-edge：自己接管 inset，否则顶栏会被状态栏/挖孔压住。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        buildUi()
        applyWindowInsets()
        applyTheme()

        // 预初始化 TTS：进页面就把引擎拉起来，点「朗读全文」时不用再等几百毫秒。
        readAloud = ReadAloudController(this, readAloudCallbacks)
        readAloud.setSpeed(speed)
        readAloud.prepare()
        refreshReadButtons()

        // 旋转/分屏重建：直接用保存下来的正文与滚动位置重绘，不再重新抽取（长文要再等一次
        // 「正在提取正文」），也不再对需要登录态的页面重新发 GET（审计 2026-12-22 P3）。
        val restored = restoreExtracted(savedInstanceState)
        if (restored != null) {
            renderContent(restored, restoreScroll = savedInstanceState?.getInt(STATE_SCROLL, 0) ?: 0)
        } else {
            loadContent()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 只在正文体量可控时保存（Binder 事务上限约 500KB）；超长文章宁可重新抽取。
        val total = paragraphs.sumOf { it.length }
        if (paragraphs.isEmpty() || total > MAX_SAVED_TEXT_CHARS) return
        outState.putStringArrayList(STATE_PARAGRAPHS, ArrayList(paragraphs))
        outState.putString(STATE_TITLE, articleTitle)
        outState.putString(STATE_SITE, siteName)
        outState.putInt(STATE_CHARS, total)
        outState.putInt(STATE_SCROLL, scrollView.scrollY)
    }

    override fun onStop() {
        // 与 rc28 W2 的边界一致：不做后台朗读，Activity 不可见就停。
        autoRead = false
        if (::readAloud.isInitialized) readAloud.stop()
        selectionReadMode = false
        clearHighlight()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        if (::readAloud.isInitialized) readAloud.release()
        super.onDestroy()
    }

    // ---------------- 内容加载 ----------------

    private fun loadContent() {
        val html = intent?.getStringExtra(EXTRA_HTML)
        if (!html.isNullOrBlank()) {
            extractAndRender(html)
            return
        }
        if (pageUrl.isBlank()) {
            showFailure(ReaderTexts.NO_CONTENT)
            return
        }
        val surface = ActiveSurface.current
        if (surface != null) {
            // 优先用活着的渲染器：拿到的是动态 DOM + 登录态页面，比重新请求更接近用户看到的正文
            showBusy("正在提取正文…")
            scope.launch {
                val dom = awaitSourceHtml(surface)
                if (isFinishing || isDestroyed) return@launch
                if (!dom.isNullOrBlank()) extractAndRender(dom) else fetchFromNetwork()
            }
            return
        }
        fetchFromNetwork()
    }

    private fun fetchFromNetwork() {
        showBusy("正在加载网页…")
        scope.launch {
            val html = withContext(Dispatchers.IO) { fetchHtml(pageUrl) }
            if (isFinishing || isDestroyed) return@launch
            if (html.isNullOrBlank()) showFailure(ReaderTexts.FETCH_FAILED) else extractAndRender(html)
        }
    }

    private fun extractAndRender(html: String) {
        showBusy("正在提取正文…")
        scope.launch {
            val result = withContext(Dispatchers.IO) { extract(html) }
            if (isFinishing || isDestroyed) return@launch
            if (result == null) showFailure(ReaderTexts.EXTRACT_FAILED) else renderContent(result)
        }
    }

    /** 抽正文 + 判定「能不能进阅读模式」。抽取器本身不抛异常，这里仍兜一层。 */
    private fun extract(html: String): Extracted? {
        val article = runCatching { ReadabilityExtractor.extract(html, pageUrl.ifBlank { null }) }
            .getOrNull() ?: return null
        val list = ReaderParagraphs.split(article.text)
        if (!ReaderParagraphs.isReadable(article.text, list)) return null
        val title = givenTitle
            ?: article.title.takeIf { it.isNotBlank() }
            ?: "阅读模式"
        return Extracted(
            title = title,
            siteName = article.siteName,
            paragraphs = list,
            charCount = article.charCount,
        )
    }

    /** 从 saved state 恢复正文；没有（首次进入 / 正文过长未保存）返回 null。 */
    private fun restoreExtracted(state: Bundle?): Extracted? {
        val bundle = state ?: return null
        val saved = bundle.getStringArrayList(STATE_PARAGRAPHS)?.takeIf { it.isNotEmpty() } ?: return null
        return Extracted(
            title = bundle.getString(STATE_TITLE)?.takeIf { it.isNotBlank() }
                ?: ReaderTexts.titleOrFallback(givenTitle),
            siteName = bundle.getString(STATE_SITE),
            paragraphs = saved,
            charCount = bundle.getInt(STATE_CHARS, saved.sumOf { it.length })
        )
    }

    private fun renderContent(result: Extracted, restoreScroll: Int = 0) {
        paragraphs = result.paragraphs
        articleTitle = result.title
        siteName = result.siteName
        headerTitle.text = result.title
        activeParagraph = -1
        selectionReadMode = false
        contentColumn.removeAllViews()
        paragraphViews.clear()

        titleView = TextView(this).apply {
            text = result.title
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(0f, 1.3f)
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        contentColumn.addView(titleView, matchWrap())

        metaView = TextView(this).apply {
            text = ReaderTexts.statsLabel(result.paragraphs.size, result.charCount, result.siteName)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(2), 0, dp(2), dp(10))
        }
        contentColumn.addView(metaView, matchWrap())

        result.paragraphs.forEach { paragraph ->
            val view = TextView(this).apply {
                text = paragraph
                setTextIsSelectable(true)
                setPadding(dp(2), dp(12), dp(2), dp(12))
                attachSelectionReader(this)
            }
            paragraphViews.add(view)
            contentColumn.addView(view, matchWrap())
        }

        hideStatus()
        applyTextSize()
        applyTheme()
        if (restoreScroll > 0) scrollView.post { scrollView.scrollTo(0, restoreScroll) } else scrollView.scrollTo(0, 0)
        scrollView.post { updateProgress() }
        if (autoRead) {
            // 长按菜单「朗读全文」：进阅读页就开读，不用再点一次
            autoRead = false
            startReadAloud()
        }
    }

    private fun showBusy(message: String) {
        statusCard.visibility = View.VISIBLE
        loadingBar.visibility = View.VISIBLE
        statusText.text = message
        statusAction.visibility = View.GONE
    }

    private fun hideStatus() {
        statusCard.visibility = View.GONE
    }

    /** 抽取失败：明确写「本页无法进入阅读模式」，并给返回浏览器的出口。 */
    private fun showFailure(message: String) {
        statusCard.visibility = View.VISIBLE
        loadingBar.visibility = View.GONE
        statusText.text = "$message\n\n${ReaderTexts.hintFor(message)}"
        statusAction.visibility = View.VISIBLE
        progressLabel.text = ReaderProgress.label(0)
        progressBar.progress = 0
        if (message == ReaderTexts.EXTRACT_FAILED) headerTitle.text = message
    }

    // ---------------- 界面搭建 ----------------

    private fun buildUi() {
        rootView = FrameLayout(this)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        topBar = buildTopBar()
        column.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = false
        }
        column.addView(progressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setOnScrollChangeListener { _, _, _, _, _ -> updateProgress() }
        }
        contentColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(48))
        }
        scrollView.addView(
            contentColumn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        column.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bottomBar = buildBottomBar()
        column.addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        rootView.addView(
            column,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        statusCard = buildStatusCard()
        rootView.addView(
            statusCard,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        setContentView(rootView)
        applySystemBars()
    }

    private fun buildTopBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 上下 2dp + 48dp 返回热区 ≈ 原来 6+40+6 的总高度，顶栏高度不变。
            setPadding(dp(4), dp(2), dp(10), dp(2))
        }
        bar.addView(
            iconAction("←") { finish() },
            // 返回是阅读器里最高频的动作：热区做到 48dp（AUD-06）。
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        headerTitle = TextView(this).apply {
            text = articleTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(6), 0)
        }
        bar.addView(
            headerTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        progressLabel = TextView(this).apply {
            text = ReaderProgress.label(0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        bar.addView(
            progressLabel,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return bar
    }

    private fun buildBottomBar(): LinearLayout {
        // 主操作「朗读全文」固定在左下，不再被挤进横滑行最右侧：
        // 360dp 屏 + 三个胶囊时它贴着屏幕右边缘，320dp/大字号下要横滑才点得到（UI 复核）。
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val rowScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }
        fontButton = pillButton("A-") { changeFontSize(-1) }
        themeButton = pillButton(themeLabel()) { toggleTheme() }
        speedButton = pillButton(ReadAloudText.formatSpeed(speed)) { cycleSpeed() }
        pauseButton = pillButton("暂停") { togglePause() }
        readButton = pillButton("朗读全文") { toggleRead() }
        // 「A+」与当前字号提示合在一起：点一下变大，同时不丢「现在多大」的信息。
        val fontUp = pillButton("A+") { changeFontSize(1) }
        val fontValue = pillButton(fontSize.label) { }
        fontValue.isFocusable = false
        // 纯展示：留着 clickable 会让读屏把它念成「按钮」却点不动（UI 复核）。
        fontValue.isClickable = false
        fontValue.setTextColor(theme.text)
        fontValueButton = fontValue
        // 没在朗读时不显示「暂停」，但保留视图（避免在底栏里反复增删导致跳动）
        pauseButton.visibility = View.GONE
        listOf(readButton).forEach { button ->
            bar.addView(
                button,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(6)
                }
            )
        }
        listOf(fontButton, fontValue, fontUp, themeButton, speedButton, pauseButton).forEach { button ->
            row.addView(
                button,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
            )
        }
        rowScroll.addView(
            row,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        bar.addView(
            rowScroll,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        return bar
    }

    private fun buildStatusCard(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(40), dp(28), dp(40))
            // 遮罩吃掉点击，避免读不到正文时还能点到下面的空内容
            isClickable = true
        }
        loadingBar = ProgressBar(this).apply { isIndeterminate = true }
        card.addView(loadingBar, LinearLayout.LayoutParams(dp(32), dp(32)))
        statusText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.4f)
            setPadding(0, dp(14), 0, 0)
            text = "正在提取正文…"
        }
        card.addView(
            statusText,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        statusAction = TextView(this).apply {
            text = "返回浏览器"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(10), dp(22), dp(10))
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { finish() }
        }
        card.addView(
            statusAction,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(22) }
        )
        return card
    }

    private fun iconAction(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        gravity = Gravity.CENTER
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun pillButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(9), dp(14), dp(9))
        // 44dp 最小高度：胶囊原来只有约 36dp，拇指频繁点空（UI 复核）。
        minimumHeight = dp(44)
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    // ---------------- 外观 ----------------

    private fun applyTheme() {
        rootView.setBackgroundColor(theme.background)
        topBar.setBackgroundColor(theme.surface)
        bottomBar.setBackgroundColor(theme.surface)
        statusCard.setBackgroundColor(theme.background)
        headerTitle.setTextColor(theme.text)
        progressLabel.setTextColor(theme.secondary)
        statusText.setTextColor(theme.text)
        statusAction.setTextColor(theme.text)
        statusAction.background = roundedBg(theme.chip, dpF(20f).toFloat())
        titleView?.setTextColor(theme.text)
        metaView?.setTextColor(theme.secondary)
        progressBar.progressTintList = ColorStateList.valueOf(theme.text)
        listOf(fontButton, themeButton, speedButton, pauseButton, readButton).forEach { button ->
            button.setTextColor(theme.secondary)
            button.background = roundedBg(theme.chip, dpF(18f).toFloat())
        }
        paragraphViews.forEach { it.setTextColor(theme.text) }
        reapplyHighlight()
        applySystemBars()
    }

    private fun applySystemBars() {
        window.statusBarColor = theme.surface
        window.navigationBarColor = theme.background
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !theme.isDark
        controller.isAppearanceLightNavigationBars = !theme.isDark
    }

    /** 顶栏让出状态栏/挖孔，底栏让出导航栏（与 MainActivity 的 inset 口径一致）。 */
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            rootView.updatePadding(left = bars.left, right = bars.right)
            topBar.updatePadding(top = dp(6) + bars.top)
            bottomBar.updatePadding(bottom = bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    private fun applyTextSize() {
        titleView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.titleSp)
        paragraphViews.forEach { view ->
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.sp)
            view.setLineSpacing(0f, fontSize.lineSpacing)
        }
    }

    private fun themeLabel(): String = theme.label

    /** 字号 ±1 档（不再只能单向循环：「想调小」以前要连点三次）。 */
    private fun changeFontSize(delta: Int) {
        val next = (fontSize.ordinal + delta).coerceIn(0, ReaderFontSize.entries.lastIndex)
        if (next == fontSize.ordinal) {
            Nav.toast(if (delta > 0) "已经是最大字号" else "已经是最小字号")
            return
        }
        fontSize = ReaderFontSize.entries[next]
        writeSetting(KEY_FONT_SIZE, fontSize.ordinal)
        fontValueButton?.text = fontSize.label
        applyTextSize()
    }

    private fun toggleTheme() {
        theme = theme.toggled()
        writeSetting(KEY_THEME, theme.storeName())
        themeButton.text = themeLabel()
        applyTheme()
    }

    private fun cycleSpeed() {
        speed = ReadAloudText.nextSpeed(speed)
        writeSetting(KEY_TTS_SPEED, ReadAloudText.storeSpeed(speed))
        speedButton.text = ReadAloudText.formatSpeed(speed)
        readAloud.setSpeed(speed)
    }

    private fun updateProgress() {
        val percent = ReaderProgress.percent(scrollView.scrollY, contentColumn.height, scrollView.height)
        progressBar.progress = percent
        progressLabel.text = ReaderProgress.label(percent)
    }

    // ---------------- 朗读 ----------------

    private fun toggleRead() {
        when (readAloud.state) {
            ReadAloudController.State.IDLE -> startReadAloud()
            else -> {
                readAloud.stop()
                selectionReadMode = false
                clearHighlight()
            }
        }
    }

    private fun startReadAloud() {
        if (paragraphs.isEmpty()) {
            toast(ReadAloudText.EMPTY_MESSAGE)
            return
        }
        selectionReadMode = false
        clearHighlight()
        readAloud.setSpeed(speed)
        // 从当前可见段开始读：滚到第 10 段才点朗读时，不该从文章开头重新念
        readAloud.start(paragraphs, currentParagraphIndex())
    }

    private fun togglePause() {
        when (readAloud.state) {
            ReadAloudController.State.SPEAKING -> readAloud.pause()
            ReadAloudController.State.PAUSED -> readAloud.resume()
            ReadAloudController.State.IDLE -> Unit
        }
    }

    /** 只读选中的文字（段落选择浮动菜单里的「朗读」）。 */
    private fun readSelected(text: String) {
        // 引擎初始化期间仍在等待朗读；只在结束、停止或失败时清除选区模式。
        selectionReadMode = true
        clearHighlight()
        readAloud.start(listOf(text), 0)
    }

    private fun refreshReadButtons() {
        if (!::readAloud.isInitialized) return
        when (readAloud.state) {
            ReadAloudController.State.IDLE -> {
                readButton.text = "朗读全文"
                pauseButton.visibility = View.GONE
            }
            ReadAloudController.State.SPEAKING -> {
                readButton.text = "停止朗读"
                pauseButton.text = "暂停"
                pauseButton.visibility = View.VISIBLE
            }
            ReadAloudController.State.PAUSED -> {
                readButton.text = "停止朗读"
                pauseButton.text = "继续"
                pauseButton.visibility = View.VISIBLE
            }
        }
    }

    private fun currentParagraphIndex(): Int {
        if (paragraphViews.isEmpty()) return 0
        val probe = scrollView.scrollY + dp(24)
        val index = paragraphViews.indexOfFirst { it.top <= probe && it.bottom > probe }
        if (index >= 0) return index
        val firstVisible = paragraphViews.indexOfFirst { it.bottom > scrollView.scrollY }
        return if (firstVisible < 0) 0 else firstVisible
    }

    private fun highlight(paragraphIndex: Int) {
        if (paragraphIndex == activeParagraph) return
        paragraphViews.getOrNull(activeParagraph)?.setBackgroundColor(Color.TRANSPARENT)
        activeParagraph = paragraphIndex
        val view = paragraphViews.getOrNull(paragraphIndex) ?: return
        view.setBackgroundColor(theme.highlight)
        val top = view.top
        val visible = top >= scrollView.scrollY && view.bottom <= scrollView.scrollY + scrollView.height
        if (!visible) scrollView.smoothScrollTo(0, (top - dp(40)).coerceAtLeast(0))
    }

    private fun clearHighlight() {
        paragraphViews.forEach { it.setBackgroundColor(Color.TRANSPARENT) }
        activeParagraph = -1
    }

    private fun reapplyHighlight() {
        paragraphViews.forEach { it.setBackgroundColor(Color.TRANSPARENT) }
        paragraphViews.getOrNull(activeParagraph)?.setBackgroundColor(theme.highlight)
    }

    /**
     * 段落选中后，系统浮动菜单里加一项「朗读」：这是「朗读选中文本」的入口。
     * 不用长按弹窗，因为可选中的 TextView 长按已经被系统选区消费了。
     */
    private fun attachSelectionReader(view: TextView) {
        view.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, MENU_READ_SELECTION, Menu.NONE, "朗读")
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (item.itemId != MENU_READ_SELECTION) return false
                val start = minOf(view.selectionStart, view.selectionEnd)
                val end = maxOf(view.selectionStart, view.selectionEnd)
                val text = if (start in 0 until end && end <= view.length()) view.text.subSequence(start, end).toString() else ""
                mode.finish()
                if (text.isBlank()) toast("没有选中的文字") else readSelected(text)
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) = Unit
        }
    }

    private val readAloudCallbacks = object : ReadAloudController.Callbacks {
        override fun onStateChanged(state: ReadAloudController.State) {
            refreshReadButtons()
        }

        override fun onSegment(paragraphIndex: Int) {
            if (selectionReadMode) return
            highlight(paragraphIndex)
        }

        override fun onFinished() {
            selectionReadMode = false
            clearHighlight()
            refreshReadButtons()
            toast("朗读完成")
        }

        override fun onEngineMissing() {
            selectionReadMode = false
            clearHighlight()
            refreshReadButtons()
            showEngineDialog()
        }

        override fun onError(message: String) {
            selectionReadMode = false
            clearHighlight()
            refreshReadButtons()
            toast(message)
        }
    }

    private fun showEngineDialog() {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("无法朗读")
            .setMessage(ReadAloudText.NO_ENGINE_MESSAGE + "\n\n安装后回到本页重新点「朗读全文」。")
            .setPositiveButton("去系统设置") { _, _ -> openTtsSettings() }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 依次尝试 TTS 设置页 / 语音数据安装页 / 系统设置，都不行就提示手动路径。 */
    private fun openTtsSettings() {
        val candidates = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (candidate in candidates) {
            val opened = runCatching {
                candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(candidate)
            }.isSuccess
            if (opened) return
        }
        toast("请到系统设置 → 无障碍 → 文字转语音 中安装朗读引擎")
    }

    // ---------------- 网络 ----------------

    /** 按 URL 重新取一次 HTML：限时、限体积，按 Content-Type / meta charset 解码（老站点常是 GBK）。 */
    private fun fetchHtml(url: String): String? {
        val connection = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull() ?: return null
        return try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", userAgent())
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            BrowserDownloadMetadata.cookieFor(url)?.let { connection.setRequestProperty("Cookie", it) }
            if (connection.responseCode !in 200..299) {
                null
            } else {
                val bytes = connection.inputStream.use { readLimited(it) }
                if (bytes == null) {
                    null
                } else {
                    val charset = charsetOf(connection.contentType) ?: sniffCharset(bytes) ?: Charsets.UTF_8
                    String(bytes, charset)
                }
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_HTML_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun charsetOf(contentType: String?): Charset? {
        if (contentType.isNullOrBlank()) return null
        val charset = CHARSET_PATTERN.find(contentType)?.groupValues?.getOrNull(1) ?: return null
        return runCatching { Charset.forName(charset) }.getOrNull()
    }

    /** HTML 头部（按 Latin-1 读不受编码影响）里的 `<meta charset=...>`。 */
    private fun sniffCharset(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val charset = CHARSET_PATTERN.find(head)?.groupValues?.getOrNull(1) ?: return null
        return runCatching { Charset.forName(charset) }.getOrNull()
    }

    private fun userAgent(): String = BrowserDownloadMetadata.defaultUserAgent(this) ?: DEFAULT_UA

    // ---------------- 杂项 ----------------

    private fun toast(message: String) {
        if (isFinishing || isDestroyed) return
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun <T> readSetting(key: SettingsKey<T>, fallback: T): T {
        val repository = OlfactServices.settings ?: return fallback
        return runCatching { repository.get(key) }.getOrDefault(fallback)
    }

    private fun <T> writeSetting(key: SettingsKey<T>, value: T) {
        val repository = OlfactServices.settings ?: return
        runCatching { repository.set(key, value) }
    }

    private fun dp(value: Int): Int = dpF(value.toFloat())

    /** 抽取结果（[renderContent] 的入参，也方便单测以外的调试打印）。 */
    private data class Extracted(
        val title: String,
        val siteName: String?,
        val paragraphs: List<String>,
        val charCount: Int,
    )

    companion object {
        private const val EXTRA_URL = "reader_url"
        private const val EXTRA_TITLE = "reader_title"
        private const val EXTRA_HTML = "reader_html"
        private const val EXTRA_AUTOREAD = "reader_autoread"

        /** 旋转/分屏重建：正文与滚动位置（超过 [MAX_SAVED_TEXT_CHARS] 就不存，宁可重新抽取）。 */
        private const val STATE_PARAGRAPHS = "reader_state_paragraphs"
        private const val STATE_TITLE = "reader_state_title"
        private const val STATE_SITE = "reader_state_site"
        private const val STATE_CHARS = "reader_state_chars"
        private const val STATE_SCROLL = "reader_state_scroll"
        private const val MAX_SAVED_TEXT_CHARS = 120_000
        private const val MENU_READ_SELECTION = 0x0F01
        private const val CONNECT_TIMEOUT_MS = 12_000
        private const val READ_TIMEOUT_MS = 15_000
        private const val MAX_HTML_BYTES = 4 * 1024 * 1024

        /**
         * Intent 走 Binder，整包超过 ~1MB 会 `TransactionTooLargeException`。
         * 超过这个长度的 HTML 不内联，交给阅读页自己再向渲染器要一次 DOM（此时浏览器还活着）。
         */
        private const val MAX_INLINE_HTML_CHARS = 200_000

        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"

        private val CHARSET_PATTERN = Regex("charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)

        /** 与「查看源码」同一口径：取动态后的 outerHTML。 */
        private const val SOURCE_HTML_JS =
            "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}" +
                "catch(e){return '';}})()"

        // 阅读页自己的偏好（不属于 AppSettings 的公共键，放这里就近使用）
        private val KEY_FONT_SIZE = SettingsKey("reader.font_size", 1)
        private val KEY_THEME = SettingsKey("reader.theme", "light")

        /** TTS 语速：按契约用 `more.tts_speed`（字符串 "1.0"），与设置页共用同一存储。 */
        private val KEY_TTS_SPEED = SettingsKey("more.tts_speed", "1.0")

        /**
         * 打开阅读模式。
         *
         * @param html 当前页 `document.documentElement.outerHTML`（推荐传：带登录态与动态 DOM）；
         *             传 null 时先问活着的渲染器要 DOM，再退化成按 [url] 重新请求。
         */
        fun newIntent(
            context: Context,
            url: String,
            title: String? = null,
            html: String? = null,
            autoRead: Boolean = false,
        ): Intent = Intent(context, ReaderActivity::class.java).apply {
            putExtra(EXTRA_URL, url)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_HTML, html)
            putExtra(EXTRA_AUTOREAD, autoRead)
        }

        /**
         * 菜单接线用：从当前页打开阅读模式。
         *
         * 有活着的渲染器就要一次动态 DOM（`document.documentElement.outerHTML`），
         * 登录态页面/JS 渲染出的正文才进得去；渲染器不在时退回按 URL 重新抓。
         * 超大 HTML（> [MAX_INLINE_HTML_CHARS]）不塞进 Intent，避免超 Binder 限制。
         * 调用方（主菜单 / 长按菜单）只需要三行：
         * ```
         * val tab = BrowserSession.current()
         * tab?.url?.takeIf { it.isNotBlank() }?.let {
         *     ReaderActivity.openFromCurrentPage(activity, it, tab.title)
         * }
         * // 长按菜单「朗读全文」：autoRead = true，进页即开读
         * ReaderActivity.openFromCurrentPage(activity, url, title, autoRead = true)
         * ```
         */
        fun openFromCurrentPage(
            activity: Activity,
            url: String,
            title: String?,
            autoRead: Boolean = false,
        ) {
            val surface = ActiveSurface.current
            if (surface == null) {
                activity.startActivity(newIntent(activity, url, title, autoRead = autoRead))
                return
            }
            // 抓正文最长要等 4 秒：先给一句反馈，否则点完菜单消失、页面不动，像没点上。
            android.widget.Toast.makeText(activity, "正在提取正文…", android.widget.Toast.LENGTH_SHORT).show()
            openScope.launch {
                val html = awaitSourceHtml(surface)
                if (activity.isFinishing || activity.isDestroyed) return@launch
                val inline = html?.takeIf { it.length <= MAX_INLINE_HTML_CHARS }
                activity.startActivity(newIntent(activity, url, title, inline, autoRead))
            }
        }

        /** [openFromCurrentPage] 的取 DOM 协程；只做 4 秒以内的等待，不持有 Activity 生命周期。 */
        private val openScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /**
         * 取当前页 outerHTML；渲染器不回调时最多等 [JS_TIMEOUT_MS] 就放弃，
         * 不让入口一直无反应（实例的 loadContent 与伴生对象的 openFromCurrentPage 共用）。
         */
        private suspend fun awaitSourceHtml(surface: cn.olfact.core.api.BrowserSurface): String? =
            withTimeoutOrNull(JS_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    try {
                        surface.evaluateJavascript(SOURCE_HTML_JS) { raw ->
                            if (continuation.isActive) continuation.resume(raw)
                        }
                    } catch (_: Throwable) {
                        if (continuation.isActive) continuation.resume("")
                    }
                }
            }?.let { raw ->
                runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull()
            }

        /** `evaluateJavascript` 回调超时：渲染器卡死时不把用户挂在“正在提取正文”。 */
        private const val JS_TIMEOUT_MS = 4_000L
    }
}
