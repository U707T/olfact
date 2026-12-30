package cn.olfact.core.uikit

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.annotation.RequiresApi

/**
 * 实时背景模糊（对齐 Via 的材质实现）。
 *
 * Via 用 `RenderNode` 把浮层下面的视图重新录进一个带 `RenderEffect.createBlurEffect`
 * 的节点，再以 1/3 缩放绘制、放大 3 倍；这样底层内容（滚动、切页、视频）变化时
 * 模糊背景跟着变，而不是打开瞬间截一张死图。
 *
 * 这里把同一套思路做成一个 `Drawable`：把它设到浮层的背景 View 上，它每帧从
 * 根窗口里收集位于浮层之下、可见的兄弟视图，按需录进 [RenderNode] 并绘制。
 *
 * - API 31+ 且用户开启「实时模糊（实验）」时走实时 [RenderEffect] 路径；
 * - 默认关闭，或更低版本 / 非硬件加速时 [isLive] 为 false，调用方继续用
 *   [BackdropBlur] 的静态位图兜底。
 */
@RequiresApi(Build.VERSION_CODES.S)
class LiveBackdropBlur(private val host: View) : Drawable() {

    /** 模糊半径（像素）：与 Via 的 16.67 对齐。 */
    var radius: Float = DEFAULT_RADIUS

    /** 录屏缩放：Via 先缩 1/3 再放大，降低每帧录制的像素量。 */
    var scale: Float = DEFAULT_SCALE

    private var node: RenderNode? = null
    private val sources = ArrayList<View>()
    private val sourceNodes = HashMap<View, RenderNode>()
    private var attached = false
    private var alphaValue = 255

    private val hostLocation = IntArray(2)
    private val sourceLocation = IntArray(2)

    /** 当前是否真的在走实时模糊（API 31+、已挂载、硬件加速）。 */
    val isLive: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && attached &&
            host.isHardwareAccelerated && !isSoftwareRender()

    /** Robolectric / 软件画布不支持 drawRenderNode：这类环境自动退回静态位图路径。 */
    private fun isSoftwareRender(): Boolean =
        Build.FINGERPRINT.startsWith("robolectric") || Build.HARDWARE == "robolectric"

    /** 挂到宿主窗口后开始跟踪底层视图。 */
    fun attach() {
        if (attached) return
        attached = true
        host.addOnAttachStateChangeListener(attachListener)
        collectSources()
        host.invalidate()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun detach() {
        if (!attached) return
        attached = false
        host.removeOnAttachStateChangeListener(attachListener)
        sources.clear()
        sourceNodes.clear()
        node?.discardDisplayList()
        node = null
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        collectSources()
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            collectSources()
            host.invalidate()
        }

        override fun onViewDetachedFromWindow(v: View) {
            node?.discardDisplayList()
            node = null
        }
    }

    /**
     * 从根窗口收集位于 [host] 之下的可见兄弟视图（逐层向上找）。
     *
     * 只取与宿主同属一个窗口、绘制顺序在宿主之前的节点；浮层自身不会被录进来，
     * 避免递归/自引用。
     */
    private fun collectSources() {
        sources.clear()
        var current: View = host
        while (current.parent is ViewGroup) {
            val parent = current.parent as ViewGroup
            val index = parent.indexOfChild(current)
            for (i in index - 1 downTo 0) {
                val sibling = parent.getChildAt(i)
                if (sibling === host) continue
                if (sibling.visibility != View.VISIBLE) continue
                if (sibling.width <= 0 || sibling.height <= 0) continue
                // 只取与宿主平级、位于宿主之前的兄弟：它们的绘制顺序在宿主之前。
                // 不再往兄弟内部递归找，避免把浮层自身所在的分支录进来。
                sources.add(sibling)
            }
            // 到达窗口根（DecorView 的父级是 ViewRootImpl，不是 ViewGroup）就停。
            if (parent.parent !is ViewGroup) break
            current = parent
        }
        // 同层里越靠后的绘制顺序越在上面：反转后从底向上录，保证叠放关系正确。
        sources.reverse()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        if (!isLive) return
        val renderNode = node ?: createNode().also { node = it }
        val recording = renderNode.beginRecording(
            (bounds.width() * scale).toInt().coerceAtLeast(1),
            (bounds.height() * scale).toInt().coerceAtLeast(1)
        )
        try {
            recording.scale(scale, scale)
            host.getLocationInWindow(hostLocation)
            for (source in sources) {
                if (!source.isShown) continue
                source.getLocationInWindow(sourceLocation)
                val sourceNode = sourceNodes.getOrPut(source) {
                    RenderNode("backdrop-source").apply { setUseCompositingLayer(true, null) }
                }
                sourceNode.setPosition(0, 0, source.width, source.height)
                val sourceCanvas = sourceNode.beginRecording(source.width, source.height)
                try {
                    source.draw(sourceCanvas)
                } finally {
                    sourceNode.endRecording()
                }
                val save = recording.save()
                recording.translate(
                    (sourceLocation[0] - hostLocation[0]).toFloat(),
                    (sourceLocation[1] - hostLocation[1]).toFloat()
                )
                recording.drawRenderNode(sourceNode)
                recording.restoreToCount(save)
            }
        } finally {
            renderNode.endRecording()
        }
        val save = canvas.save()
        canvas.scale(1f / scale, 1f / scale)
        canvas.drawRenderNode(renderNode)
        canvas.restoreToCount(save)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun createNode(): RenderNode =
        RenderNode("backdrop-blur").apply {
            setUseCompositingLayer(true, null)
            alpha = alphaValue / 255f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
            }
        }

    @RequiresApi(Build.VERSION_CODES.S)
    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        node?.alpha = alpha / 255f
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        const val DEFAULT_RADIUS = 16.67f
        const val DEFAULT_SCALE = 1f / 3f
    }
}

/**
 * 实时模糊的环境判定（放在 `@RequiresApi` 类之外，低版本也能安全调用）。
 * 默认关闭：只有用户在设置里开启「实时模糊（实验）」且环境满足时才返回 true。
 */
object LiveBlurSupport {
    fun supported(view: View): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            view.isHardwareAccelerated &&
            !Build.FINGERPRINT.startsWith("robolectric") &&
            Build.HARDWARE != "robolectric" &&
            liveBlurEnabled()

    private fun liveBlurEnabled(): Boolean =
        cn.olfact.core.api.OlfactServices.settings?.let { repo ->
            runCatching {
                repo.get(cn.olfact.core.api.SettingsKey("ui.live_blur", false))
            }.getOrDefault(false)
        } ?: false
}
