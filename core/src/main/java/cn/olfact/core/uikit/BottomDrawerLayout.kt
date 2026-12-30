package cn.olfact.core.uikit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import cn.olfact.core.R

/**
 * Via 式底部抽屉外壳（标签页列表用）。
 *
 * 结构：
 * ```
 * 模糊底图（打开前截取当前页面，1/8 小图模糊）
 * └ 遮罩（点击返回上一级）
 *   └ 底部面板（顶部 22dp 圆角、半透明底、细边、顶部小把手）
 *     └ 页面内容（XML 里写的第一个子 View）
 * ```
 *
 * 和 [SheetPageView] 的区别：面板贴底、高度按比例固定，上面露出被压暗/模糊的当前页面，
 * 底栏仍留在面板外可见（抽屉压在内容区上，不占底栏）。面板自己消费触摸，点遮罩才关闭。
 */
class BottomDrawerLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val backdropView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    /** 实时模糊（API 31+）：底层内容变化时跟着变；低版本保留静态位图兜底。按需创建。 */
    private var liveBackdrop: LiveBackdropBlur? = null
    private val scrim = View(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.uikit_drawer_scrim))
        isClickable = true
        isFocusable = true
        contentDescription = "返回上一级"
        setOnClickListener { onBack?.invoke() }
    }
    private val panel = FrameLayout(context).apply {
        background = ContextCompat.getDrawable(context, R.drawable.uikit_bg_bottom_drawer)
        clipToOutline = true
        // 面板空白处不能穿透到遮罩，否则点一下标题就关掉抽屉。
        // 用触摸监听而不是 clickable：后者会把整块面板变成一个无标签的读屏焦点
        // （SheetPageView 也是同一口径）。
        setOnTouchListener { _, _ -> true }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val handle = View(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = context.dpF(2f).toFloat()
            setColor(ContextCompat.getColor(context, R.color.uikit_text_hint))
        }
        alpha = 0.55f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 点遮罩 / 返回键关闭抽屉。 */
    var onBack: (() -> Unit)? = null

    /** 面板占内容区高度的比例；太高会盖住太多页面，太低列表滚不动。 */
    var panelHeightRatio: Float = 0.68f

    /** 预览/截图工具里关掉入场动画。 */
    var animateEnter: Boolean = true

    private var content: View? = null
    private var backdrop: Bitmap? = null
    private var backdropRequested = false
    private var backdropToken: Long? = null
    private val revealBackdrop = Runnable { backdropToken = null }
    private var enterPlayed = false

    init {
        addView(backdropView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(
            panel,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.BOTTOM
            }
        )
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        // 构造函数里已经加了底图/遮罩/面板；XML 写的内容会排在它们后面，这里挪进面板。
        val xmlChild = (0 until childCount)
            .map { getChildAt(it) }
            .firstOrNull { it !== backdropView && it !== scrim && it !== panel }
            ?: return
        removeView(xmlChild)
        content = xmlChild
        panel.addView(
            xmlChild,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                topMargin = context.dpF(18f)
            }
        )
        panel.addView(
            handle,
            LayoutParams(context.dpF(36f), context.dpF(4f)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = context.dpF(8f)
            }
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredHeight = MeasureSpec.getSize(heightMeasureSpec)
            .takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        // 横屏/分屏/键盘弹出时可用高度可能低于 260dp：先夹住下限，避免 coerceIn 的
        // 空区间抛 IllegalArgumentException（导致崩溃）。
        val minHeight = context.dpF(260f).coerceAtMost(measuredHeight)
        val target = (measuredHeight * panelHeightRatio).toInt().coerceIn(minHeight, measuredHeight)
        val lp = panel.layoutParams
        if (lp.height != target) {
            lp.height = target
            panel.layoutParams = lp
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** 读屏把抽屉读成一个面板而不是零散控件。 */
    fun setPaneTitle(title: CharSequence) {
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(this, title)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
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
                if (!LiveBlurSupport.supported(backdropView)) backdropView.visibility = View.GONE
                postDelayed(revealBackdrop, BACKDROP_WAIT_TIMEOUT_MS)
            }
        }
        if (!enterPlayed && animateEnter) {
            enterPlayed = true
            scrim.alpha = 0f
            panel.translationY = context.dpF(40f).toFloat()
            scrim.animate().alpha(1f).setDuration(180L).start()
            panel.animate().translationY(0f).setDuration(220L).start()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(revealBackdrop)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            liveBackdrop?.detach()
        }
        liveBackdrop = null
        backdropToken?.let { SheetBackdrop.cancel(it) }
        backdropToken = null
        if (backdrop != null) {
            backdropView.setImageDrawable(null)
            backdrop?.recycle()
            backdrop = null
        }
        super.onDetachedFromWindow()
    }

    private fun applyBackdrop(bitmap: Bitmap?) {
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
            backdropView.alpha = 0f
            backdropView.visibility = View.VISIBLE
            backdropView.animate().alpha(1f).setDuration(150L).start()
        }
    }

    private companion object {
        const val BACKDROP_WAIT_TIMEOUT_MS = 320L
    }
}
