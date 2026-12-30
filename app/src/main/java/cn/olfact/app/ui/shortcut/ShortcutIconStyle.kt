package cn.olfact.app.ui.shortcut

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import androidx.core.content.ContextCompat
import cn.olfact.app.R

/**
 * 首页快捷方式、编辑弹窗与图标选择器共用的圆形图标样式。
 *
 * - 内置/纯色图标：柔和的上下渐变圆底 + 白色字形；
 * - 网络图标：浅色圆底 + 细描边，favicon 居中内缩显示（不再把 16px 小图铺满整圆裁切放大，
 *   既避免把标志裁掉，也明显减轻低分辨率图标的发糊感）；
 * - 网络图标加载失败：退回彩色圆底 + 字形，而不是留下一个半透明的地球占位。
 */
object ShortcutIconStyle {
    private const val GLYPH_PADDING_RATIO = 0.26f
    private const val NETWORK_PADDING_RATIO = 0.14f
    private const val GLYPH_TAG = "olfact.icon.glyph"

    fun applyGlyph(
        view: ImageView,
        circleColor: Int,
        glyphRes: Int,
        glyphColor: Int,
        iconPx: Int
    ) {
        // 清掉上一条网络图标的请求标记：否则它的迟到回调仍会通过校验，把颜色/内置图标盖掉。
        view.setTag(R.id.olfact_icon_request, GLYPH_TAG)
        view.background = circleDrawable(circleColor)
        view.clipToOutline = true
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.imageTintList = ColorStateList.valueOf(glyphColor)
        view.setImageResource(glyphRes)
        val pad = (iconPx * GLYPH_PADDING_RATIO).toInt()
        view.setPadding(pad, pad, pad, pad)
        view.alpha = 1f
    }

    fun applyNetwork(
        context: Context,
        view: ImageView,
        iconUrl: String,
        referer: String?,
        targetPx: Int,
        iconPx: Int,
        fallbackCircle: Int,
        fallbackGlyphRes: Int,
        fallbackGlyphColor: Int,
        onLoaded: () -> Unit = {},
        onFailed: () -> Unit = {}
    ) {
        view.background = networkDrawable(context)
        view.clipToOutline = true
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.imageTintList = ColorStateList.valueOf(fallbackGlyphColor)
        view.setImageResource(fallbackGlyphRes)
        val pad = (iconPx * GLYPH_PADDING_RATIO).toInt()
        view.setPadding(pad, pad, pad, pad)
        view.alpha = 1f
        ShortcutIconLoader.loadInto(
            context = context,
            url = iconUrl,
            view = view,
            targetPx = targetPx,
            referer = referer,
            onLoaded = {
                view.imageTintList = null
                view.scaleType = ImageView.ScaleType.FIT_CENTER
                val loadedPad = (iconPx * NETWORK_PADDING_RATIO).toInt()
                view.setPadding(loadedPad, loadedPad, loadedPad, loadedPad)
                onLoaded()
            },
            onFailed = {
                applyGlyph(view, fallbackCircle, fallbackGlyphRes, fallbackGlyphColor, iconPx)
                onFailed()
            }
        )
    }

    private fun circleDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        colors = intArrayOf(lighten(color, 0.12f), color)
        orientation = GradientDrawable.Orientation.TOP_BOTTOM
    }

    private fun networkDrawable(context: Context): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
        setStroke(
            context.resources.displayMetrics.density.coerceAtLeast(1f).toInt(),
            ContextCompat.getColor(context, R.color.divider)
        )
    }

    private fun lighten(color: Int, amount: Float): Int {
        val ratio = amount.coerceIn(0f, 1f)
        val a = Color.alpha(color)
        val r = (Color.red(color) + (255 - Color.red(color)) * ratio).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * ratio).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * ratio).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }
}
