package cn.olfact.core.uikit

import cn.olfact.core.R
import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * 大标题页头：第一行返回箭头，第二行 24sp 粗体标题。
 *
 * 对齐原版 6.82 设置子页（docs/refs/18-设置-基本设置.jpg）：返回**图形** 24dp、标题 24sp 粗体、
 * 页头下方 28dp 再进内容区。热区从 24dp 放大到 44dp（图形不变），页头因此比原版高约 20dp——
 * 24dp 的返回箭头在大屏单手握持时经常点空，可用性优先于这 20dp 的绝对对齐。
 */
class PageHeader @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val backButton = ImageView(context).apply {
        setImageResource(R.drawable.uikit_ic_back)
        imageTintList = ContextCompat.getColorStateList(context, R.color.uikit_text_primary)
        scaleType = ImageView.ScaleType.FIT_CENTER
        // 视觉箭头仍是 24dp，热区 44dp（AUD-06 那轮漏了这里；13 个设置子页都用它）。
        setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
        layoutParams = LayoutParams(context.dp(44), context.dp(44)).apply {
            marginStart = context.dp(2)
        }
        contentDescription = "返回"
        setOnClickListener { onBack?.invoke() }
    }

    private val actionRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }

    private val backRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(backButton)
        addView(actionRow, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_text_primary))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(context.dp(20), context.dp(8), 0, 0)
    }

    var onBack: (() -> Unit)? = null

    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    /** 页头与下方内容的间距（首页可调小）。 */
    var bottomPaddingDp: Int = 28
        set(value) {
            field = value
            setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(value))
        }

    init {
        orientation = VERTICAL
        setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(28))
        addView(backRow, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(44)))
        addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun addAction(iconRes: Int, description: String? = null, onClick: () -> Unit) {
        val v = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ContextCompat.getColorStateList(context, R.color.uikit_text_primary)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            layoutParams = LayoutParams(context.dp(44), context.dp(44))
            contentDescription = description
            setOnClickListener { onClick() }
        }
        actionRow.addView(v)
    }

    fun hideBack() {
        backButton.visibility = View.GONE
    }
}
