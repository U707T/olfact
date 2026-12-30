package cn.olfact.core.uikit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import cn.olfact.core.R

/**
 * 一级菜单页外壳，逐项复刻原版 6.82 的「面板页」（`activit_history` / `activit_js_list`）。
 *
 * 结构：
 * ```
 * 遮罩 #66000000（点击返回上一级，占屏 90dp）
 * └ 白色面板：顶部 16dp 圆角 + 1.2dp 灰边（uikit_bg_sheet_edge）
 *   ├ 页头 44dp：标题 20sp #222222（左 10dp）、右侧动作按钮 66×28dp
 *   ├ 搜索条（可选）：36dp / 8dp 圆角 / #F2F2F2 / 14sp
 *   ├ 内容区（RecyclerView / 空态）
 *   └ 底部动作条（可选，多选时 44dp：全选 / 反选 / 删除 / 完成）
 * ```
 *
 * 面板距屏幕顶 90dp（设置首页 194dp）：原版这个 90dp 含状态栏，而本项目的内容区
 * 已经被系统栏内缩过，所以按「屏幕坐标 - 本 View 的窗口 y」换算，避免面板整体下移。
 */
class SheetPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val scrim = View(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.uikit_sheet_scrim))
        isClickable = true
        isFocusable = true
        contentDescription = "返回上一级"
        setOnClickListener { onBack?.invoke() }
    }

    private val panel = FrameLayout(context).apply {
        background = ContextCompat.getDrawable(context, R.drawable.uikit_bg_sheet_edge)
        clipToOutline = true
        // 面板空白处（标题栏、列表末尾等）不能穿透到后面的遮罩，否则点一下标题就退出页面。
        // 用触摸监听而不是 clickable：只消费事件，不把整块面板标成可点击的无障碍控件。
        setOnTouchListener { _, _ -> true }
    }

    /**
     * 轻量模糊底图（由 Nav 在打开面板前同步截取，只占约 150KB）。
     * 默认不显示：模糊开关关闭或截取失败时保持原来的纯色遮罩。
     */
    private val backdropView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    /** 实时模糊（API 31+）：底层内容变化时跟着变；低版本保留静态位图兜底。按需创建。 */
    private var liveBackdrop: LiveBackdropBlur? = null
    private var backdrop: Bitmap? = null
    private var backdropRequested = false
    private var backdropToken: Long? = null
    /**
     * 等底图超时：面板早已可见（入场动画不再等底图），这里只结束等待状态；
     * 位图若稍后才到，[applyBackdrop] 仍会淡入。
     */
    private val revealBackdrop = Runnable { backdropToken = null }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    /** 44dp 页头。 */
    val header = SheetPageHeader(context)

    /** 搜索条；默认隐藏，调用方按页面需要设 VISIBLE 并用 [SheetSearchBar.hint] 赋值。 */
    val search = SheetSearchBar(context)

    /** 内容区（放 RecyclerView / 空态 / 分组）。 */
    val body = FrameLayout(context)

    /** 底部动作条（多选态）；默认隐藏。 */
    val actionBar = SheetActionBar(context)

    /** 面板顶边距：状态栏下方再留的 dp（原版运行时代码是「状态栏 + 86dp」）。 */
    var panelTopDp: Int = 86
        set(value) {
            field = value
            resolvePanelTop()
        }

    /**
     * 面板底色：一级列表页用 [R.drawable.uikit_bg_sheet_edge]（白底 + 1.2dp 灰边，
     * 原版 shape_top_border_radius）；设置首页用 [R.drawable.uikit_bg_sheet_gray]
     * （原版 bg_round_gray，#F2F2F2）。
     */
    var panelBackgroundRes: Int = R.drawable.uikit_bg_sheet_edge
        set(value) {
            field = value
            panel.setBackgroundResource(value)
        }

    /** 进入动画开关：预览/截图工具里关掉，避免截到半透明的中间帧。 */
    var animateEnter: Boolean = true

    var onBack: (() -> Unit)? = null
        set(value) {
            field = value
            scrim.contentDescription = "返回上一级"
        }

    private var topResolved = false
    private var enterPlayed = false
    private var statusBarInset = -1

    init {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            if (top != statusBarInset) {
                statusBarInset = top
                resolvePanelTop()
            }
            insets
        }
        // 模糊底图在遮罩之下，遮罩负责压暗与点击返回。
        addView(
            backdropView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        addView(
            scrim,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        addView(
            panel,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                topMargin = context.dp(panelTopDp)
            }
        )
        panel.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        column.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dp(44)
            )
        )
        search.visibility = View.GONE
        column.addView(
            body,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        column.addView(
            actionBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dp(44)
            )
        )
        actionBar.visibility = View.GONE
    }

    /**
     * 把搜索条放进 44dp 页头（原版历史页就是「标题 + 搜索 + 删除」同一行）。
     *
     * @param heightDp 原版历史 28dp；插件页的搜索条在页头下方，用 [searchBelow]。
     */
    fun searchInline(hint: String, heightDp: Int = 28, radiusDp: Int = 14): SheetSearchBar {
        (search.parent as? android.view.ViewGroup)?.removeView(search)
        search.hint = hint
        search.setCornerRadiusDp(radiusDp)
        search.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            context.dp(heightDp)
        ).apply {
            marginStart = context.dp(10)
            marginEnd = context.dp(10)
        }
        header.inlineSlot.addView(search)
        search.visibility = View.VISIBLE
        return search
    }

    /** 搜索条独立一行（原版插件页：36dp 高、8dp 圆角、上下 5dp、左右 10dp）。 */
    fun searchBelow(hint: String, heightDp: Int = 36, radiusDp: Int = 8): SheetSearchBar {
        (search.parent as? android.view.ViewGroup)?.removeView(search)
        search.hint = hint
        search.setCornerRadiusDp(radiusDp)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            context.dp(heightDp)
        ).apply {
            marginStart = context.dp(10)
            marginEnd = context.dp(10)
            topMargin = context.dp(5)
            bottomMargin = context.dp(5)
        }
        column.addView(search, 1, lp)
        search.visibility = View.VISIBLE
        return search
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // API 31+ 且用户开启实时模糊：先把底图视图显示出来，由 LiveBackdropBlur 自己录制底层内容。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LiveBlurSupport.supported(backdropView)) {
            val live = LiveBackdropBlur(backdropView)
            liveBackdrop = live
            backdropView.visibility = View.VISIBLE
            backdropView.setImageDrawable(live)
            live.attach()
        }
        if (!backdropRequested) {
            backdropRequested = true
            val token = SheetBackdrop.consume { bitmap ->
                backdropToken = null
                removeCallbacks(revealBackdrop)
                if (isAttachedToWindow) {
                    applyBackdrop(bitmap)
                } else {
                    bitmap?.recycle()
                }
            }
            if (token != null) {
                backdropToken = token
                // PixelCopy 可能在下一帧才真正取图。等待期间只隐藏**模糊底图**，不隐藏面板本身：
                // 以前整块 INVISIBLE，等 1–320ms 位图回来才一起出现，而入场动画早就在不可见状态
                // 下播完了——用户看到「点一下先顿一下、然后面板啪地出现」（UI 复核）。
                // 底图晚到时用渐变补一次，材质变化不再影响面板出现的时机。
                if (!LiveBlurSupport.supported(backdropView)) backdropView.visibility = View.GONE
                postDelayed(revealBackdrop, BACKDROP_WAIT_TIMEOUT_MS)
            }
        }
        if (!topResolved) {
            topResolved = true
            post { resolvePanelTop(force = true) }
        }
        if (!enterPlayed && animateEnter) {
            enterPlayed = true
            // 原版观感：遮罩淡入、面板从下方轻微上移；不是整页从底部滑上来。
            scrim.alpha = 0f
            panel.translationY = context.dp(56).toFloat()
            scrim.animate().alpha(1f).setDuration(180L).start()
            panel.animate().translationY(0f).setDuration(220L).start()
        }
    }

    /** 设置模糊底图；传入 null 退回纯色遮罩。会接管并回收旧位图。 */
    fun applyBackdrop(bitmap: Bitmap?) {
        // API 31+ 已走实时模糊：静态位图只负责回收，不能盖掉 liveBackdrop。
        if (LiveBlurSupport.supported(backdropView)) {
            bitmap?.recycle()
            return
        }
        if (bitmap === backdrop) return
        backdropView.setImageDrawable(null)
        backdrop?.recycle()
        backdrop = bitmap
        if (bitmap == null) {
            backdropView.visibility = View.GONE
        } else {
            backdropView.setImageBitmap(bitmap)
            // 位图到位时淡入，避免「纯色遮罩 → 模糊图」硬切一下。
            backdropView.alpha = 0f
            backdropView.visibility = View.VISIBLE
            backdropView.animate().alpha(1f).setDuration(150L).start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(revealBackdrop)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            liveBackdrop?.detach()
        }
        liveBackdrop = null
        // 只取消本面板等待的那一次截图；已交付的位图归本面板所有并立即回收。
        backdropToken?.let { SheetBackdrop.cancel(it) }
        backdropToken = null
        if (backdrop != null) {
            backdropView.setImageDrawable(null)
            backdrop?.recycle()
            backdrop = null
        }
        visibility = View.VISIBLE
    }

    /**
     * 换算面板顶边距：目标 90dp 是「屏幕顶」口径，本 View 若已被系统栏内缩，
     * 就减掉这段偏移，保证面板在屏幕上的绝对位置与原版一致。
     */
    private fun resolvePanelTop(force: Boolean = false) {
        if (!isAttachedToWindow && !force) return
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val statusBar = if (statusBarInset >= 0) statusBarInset else loc[1]
        val target = statusBar + context.dp(panelTopDp) - loc[1]
        val margin = target.coerceAtLeast(context.dp(36))
        val lp = panel.layoutParams as LayoutParams
        if (lp.topMargin == margin) return
        lp.topMargin = margin
        panel.layoutParams = lp
    }

    private companion object {
        /** PixelCopy 正常 1–2 帧完成；留足余量后仍无结果就退回纯色遮罩，不能一直空白。 */
        const val BACKDROP_WAIT_TIMEOUT_MS = 320L
    }
}

/**
 * 一级页页头：44dp，标题 20sp #222222，右侧白底描边胶囊按钮 66×28dp。
 *
 * 原版页头没有返回箭头——返回靠点面板上方的遮罩或系统返回键。
 */
class SheetPageHeader @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_title))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private val actions = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }

    /** 页头中段插槽：原版历史页把 28dp 搜索条放在标题和「删除」之间。 */
    val inlineSlot = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(5), 0, context.dp(10), 0)
        addView(
            titleView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(5)
                marginEnd = context.dp(5)
            }
        )
        addView(inlineSlot, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(actions, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * 原版右上角文字按钮：66×28dp 的白底胶囊、8dp 圆角、1dp #F2F2F2 描边、14sp。
     *
     * 热区改为 66×44dp（整条页头高度），视觉胶囊仍按 28dp 高居中：靠 InsetDrawable 把
     * 背景上下各收 8dp，ripple 也只画在胶囊范围内（AUD-06：28dp 的可点区域太容易点丢）。
     */
    fun addTextAction(label: String, onClick: () -> Unit): TextView {
        val button = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_title))
            gravity = Gravity.CENTER
            maxLines = 1
            // 系统大字号下「当前站点」这类 4 字文案会被硬裁，补省略号。
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            background = sheetButtonBackground(context, verticalInsetDp = ACTION_VISUAL_INSET_DP)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        actions.addView(
            button,
            LayoutParams(context.dp(66), context.dp(ACTION_TOUCH_HEIGHT_DP)).apply {
                marginStart = context.dp(5)
            }
        )
        return button
    }

    /** 原版页头的 32dp 图标动作：图标视觉不变，热区放大到 44dp（AUD-06）。 */
    fun addIconAction(iconRes: Int, description: String?, onClick: () -> Unit): ImageView {
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.uikit_sheet_title)
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            // 32dp 框 + 4dp 内边距 = 24dp 图形；44dp 框 + 10dp 内边距保持同一视觉尺寸。
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            contentDescription = description
            isClickable = true
            isFocusable = true
            background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
            setOnClickListener { onClick() }
        }
        actions.addView(icon, LayoutParams(context.dp(ACTION_TOUCH_HEIGHT_DP), context.dp(ACTION_TOUCH_HEIGHT_DP)))
        return icon
    }

    /** 去掉右侧按钮（页面没有动作时）。 */
    fun hideActions() {
        actions.visibility = View.GONE
    }

    private companion object {
        /** 页头动作的可点高度：整条页头 44dp，已经是这条 bar 能给到的最大热区。 */
        const val ACTION_TOUCH_HEIGHT_DP = 44

        /** 文字胶囊的可视高度仍是 28dp：上下各收 8dp。 */
        const val ACTION_VISUAL_INSET_DP = 8
    }

    private fun sheetButtonBackground(
        context: Context,
        verticalInsetDp: Int = 0
    ): android.graphics.drawable.Drawable {
        val base = ContextCompat.getDrawable(context, R.drawable.uikit_bg_sheet_button)!!
        val mask = ContextCompat.getDrawable(context, R.drawable.uikit_bg_sheet_card)!!
        val ripple = RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#1F000000")),
            base,
            mask
        )
        if (verticalInsetDp <= 0) return ripple
        // 只把「可视胶囊」上下收窄，可点区域仍是整个 44dp 高度。
        return android.graphics.drawable.InsetDrawable(
            ripple,
            0,
            context.dp(verticalInsetDp),
            0,
            context.dp(verticalInsetDp)
        )
    }
}

/**
 * 一级页搜索条：原版 `activit_js_list` 是 36dp 高、8dp 圆角；`activit_history` 是
 * 28dp 高、14dp 圆角。两种都用同一组件，尺寸由调用方给定。
 */
class SheetSearchBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private var radiusDp = 8

    val input = EditText(context).apply {
        background = null
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_title))
        setHintTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_hint))
        setPadding(context.dp(12), 0, context.dp(37), 0)
        isSingleLine = true
        maxLines = 1
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        inputType = InputType.TYPE_CLASS_TEXT
        // API 26 才有该属性；用 ViewCompat 走兼容实现（minSdk 24）。
        androidx.core.view.ViewCompat.setImportantForAutofill(
            this,
            android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        )
    }

    private val clear = ImageView(context).apply {
        setImageResource(R.drawable.uikit_ic_close)
        imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.uikit_sheet_hint)
        )
        scaleType = ImageView.ScaleType.FIT_CENTER
        // 热区跟着搜索条高度走（36dp 条 → 36×36dp；28dp 条 → 36×28dp），
        // 图标用 FIT_CENTER 在剩余空间里等比缩放，不再被 32dp 的死框限制（AUD-06）。
        setPadding(context.dp(7), context.dp(6), context.dp(7), context.dp(6))
        contentDescription = "清除"
        visibility = View.GONE
        isClickable = true
        setOnClickListener {
            input.setText("")
            input.requestFocus()
        }
    }

    var hint: String
        get() = input.hint?.toString().orEmpty()
        set(value) {
            input.hint = value
        }

    var onQueryChanged: ((String) -> Unit)? = null

    /** 按下输入法「搜索」键后回调（默认行为是收键盘 + 清焦点）。 */
    var onQueryCommitted: ((String) -> Unit)? = null

    init {
        applyBackground()
        addView(
            input,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        addView(
            clear,
            LayoutParams(context.dp(36), LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = context.dp(3)
            }
        )
        input.doAfterTextChanged { editable: Editable? ->
            clear.visibility = if (editable.isNullOrEmpty()) View.GONE else View.VISIBLE
            onQueryChanged?.invoke(editable?.toString().orEmpty())
        }
        // 输入法右下角显示「搜索」，但以前只有设置首页与帮助页监听这个键，其余 7 个面板页
        // 按下去没有任何反应（列表本来就边打边筛，只是键盘不收）。这里给一个默认实现，
        // 页面需要自定义再覆盖 setOnEditorActionListener。
        input.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                onQueryCommitted?.invoke(input.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
    }

    /** 圆角按页面覆盖（历史 14dp、插件 8dp）。 */
    fun setCornerRadiusDp(value: Int) {
        radiusDp = value
        applyBackground()
    }

    private fun applyBackground() {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(radiusDp).toFloat()
            setColor(ContextCompat.getColor(context, R.color.uikit_sheet_search))
        }
    }
}

/**
 * 多选底栏：原版 `activit_history` 底部 44dp、四等分「全选 / 反选 / 删除 / 完成」，
 * 16sp #222222。
 */
class SheetActionBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    init {
        orientation = HORIZONTAL
        background = ContextCompat.getDrawable(context, R.drawable.uikit_bg_sheet_bar)
    }

    /**
     * 多选底栏：把 [dangerIndexes] 里的项染成危险色（避免「取消」与「删除」长得一模一样），
     * 可选在左侧放一行不可点的 [statusText]（例如「已选 3 条」）。改完选项后重新调用即可。
     *
     * `onClick` 必须是最后一个参数：全仓调用都写成 `setActions(labels) { index -> … }`，
     * 尾随 lambda 只绑定最后一个形参。
     */
    fun setActions(
        labels: List<String>,
        dangerIndexes: Set<Int> = emptySet(),
        /** 左侧不可点的状态文字，例如「已选 3 条」；空则不加。 */
        statusText: CharSequence? = null,
        onClick: (Int) -> Unit,
    ) {
        removeAllViews()
        if (!statusText.isNullOrBlank()) {
            addView(TextView(context).apply {
                text = statusText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_hint))
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(context.dp(12), 0, context.dp(4), 0)
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        labels.forEachIndexed { index, label ->
            val item = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (index in dangerIndexes) R.color.uikit_danger else R.color.uikit_sheet_title
                    )
                )
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick(index) }
            }
            addView(item, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
    }
}

/**
 * 一级页列表条目：8dp 圆角白卡 + 按压反馈，外边距按原版（左右 5dp、上方 6dp）。
 */
fun sheetCard(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    background = RippleDrawable(
        ColorStateList.valueOf(Color.parseColor("#1F000000")),
        ContextCompat.getDrawable(context, R.drawable.uikit_bg_sheet_card),
        ContextCompat.getDrawable(context, R.drawable.uikit_bg_sheet_card)
    )
}

/**
 * 给条目卡片套原版外边距（item_*.xml：marginTop 6dp / marginStart 5dp / marginEnd 5dp）。
 *
 * 只改 margin、不换 `layoutParams` 的类型：RecyclerView 要求 item 的 LP 是
 * `RecyclerView.LayoutParams`，如果这里塞一个 `LinearLayout.LayoutParams` 会在
 * LayoutManager 里 ClassCastException。
 */
fun View.applySheetCardMargins(context: Context, topDp: Int = 6) {
    val lp = layoutParams
    if (lp is android.view.ViewGroup.MarginLayoutParams) {
        lp.topMargin = context.dp(topDp)
        lp.marginStart = context.dp(5)
        lp.marginEnd = context.dp(5)
        layoutParams = lp
    }
}
