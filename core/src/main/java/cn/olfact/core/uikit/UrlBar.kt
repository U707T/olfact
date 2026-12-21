package cn.olfact.core.uikit

import cn.olfact.core.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/**
 * 地址栏 / 搜索框。
 *
 * 首页用「假输入框」（点击整条进浏览器），浏览器里用真输入框。
 * 左侧图标表示当前页 DNS 状态：🔒 走 DoH、🌐 走系统 DNS（TECH-PLAN §4.5-9）。
 */
class UrlBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val statusIcon = ImageView(context).apply {
        setImageResource(R.drawable.uikit_ic_globe)
        imageTintList = ContextCompat.getColorStateList(context, R.color.uikit_text_secondary)
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LayoutParams(context.dpF(18f), context.dpF(18f)).apply { marginStart = context.dpF(14f) }
    }

    val editor: EditText = EditText(context).apply {
        background = null
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.uikit_text_row))
        setTextColor(ContextCompat.getColor(context, R.color.uikit_text_primary))
        setHintTextColor(ContextCompat.getColor(context, R.color.uikit_text_hint))
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_GO
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        setPadding(context.dpF(10f), 0, context.dpF(4f), 0)
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        // 地址栏/首页搜索框不是登录表单：明确排除出自动填充，否则系统密码管理器会在网址栏
        // 弹出账号密码建议、甚至把凭据自动填进地址栏。API 26 以下由 ViewCompat 走兼容实现。
        androidx.core.view.ViewCompat.setImportantForAutofill(
            this,
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        )
    }

    private val clearIcon = ImageView(context).apply {
        setImageResource(R.drawable.uikit_ic_close)
        imageTintList = ContextCompat.getColorStateList(context, R.color.uikit_text_hint)
        visibility = GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dpF(8f), context.dpF(8f), context.dpF(8f), context.dpF(8f))
        layoutParams = LayoutParams(context.dpF(48f), context.dpF(48f))
        contentDescription = "清除输入"
    }

    private val actionIcon = ImageView(context).apply {
        setImageResource(R.drawable.uikit_ic_scan)
        imageTintList = ContextCompat.getColorStateList(context, R.color.uikit_text_primary)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dpF(8f), context.dpF(8f), context.dpF(10f), context.dpF(8f))
        layoutParams = LayoutParams(context.dpF(48f), context.dpF(48f))
    }

    var onActionClick: (() -> Unit)? = null
    var onBarClick: (() -> Unit)? = null
    var onTextChanged: ((String) -> Unit)? = null
    var onEditorFocusChanged: ((Boolean) -> Unit)? = null
    var onSubmit: ((String) -> Unit)? = null

    /**
     * true = 输入为空时不显示右侧动作（浏览器地址条的「搜索建议」在空输入时没有候选，
     * 点它只会静默返回）。首页地址框用它做「扫一扫」，保持默认样式、不受影响。
     */
    private var hideActionWhenEmpty = false

    private var progress = 0
    /** 地址覆盖条不画输入框内进度（页面进度由浏览器页顶部 LoadingBar 表达）。 */
    private var showProgress = true
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.accentColor()
    }
    private val progressRect = RectF()

    var editable: Boolean = true
        set(value) {
            field = value
            editor.isFocusable = value
            editor.isFocusableInTouchMode = value
            editor.isCursorVisible = value
            editor.setOnClickListener(if (!value) View.OnClickListener { onBarClick?.invoke() } else null)
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.uikit_bg_urlbar)
        minimumHeight = context.dpF(48f)
        clipToPadding = false
        setWillNotDraw(false)


        addView(statusIcon)
        addView(editor)
        addView(clearIcon)
        addView(actionIcon)

        actionIcon.setOnClickListener { onActionClick?.invoke() }
        clearIcon.setOnClickListener { editor.setText("") }

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                val editing = hasFocus()
                clearIcon.visibility = if (text.isNotEmpty() && editing) VISIBLE else GONE
                actionIcon.visibility = when {
                    hideActionWhenEmpty && text.isEmpty() -> GONE
                    text.isNotEmpty() && editing -> GONE
                    else -> VISIBLE
                }
                onTextChanged?.invoke(text)
            }
        })

        editor.setOnFocusChangeListener { _, hasFocus ->
            clearIcon.visibility = if (hasFocus && editor.text.isNotEmpty()) VISIBLE else GONE
            actionIcon.visibility = when {
                hideActionWhenEmpty && editor.text.isEmpty() -> GONE
                hasFocus && editor.text.isNotEmpty() -> GONE
                else -> VISIBLE
            }
            if (hasFocus) editor.setSelection(editor.text.length)
            onEditorFocusChanged?.invoke(hasFocus)
        }

        editor.setOnEditorActionListener { _, actionId, event ->
            val isGo = actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isGo) {
                onSubmit?.invoke(editor.text.toString())
                true
            } else {
                false
            }
        }

        // 整条可点：假输入框进浏览器；真输入框直接把焦点给编辑区（扩大命中范围）。
        setOnClickListener {
            if (editable) focusEditor() else onBarClick?.invoke()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (showProgress && progress in 1..99) {
            val h = context.dpF(2f).toFloat()
            progressRect.set(0f, height - h, width * progress / 100f, height.toFloat())
            canvas.drawRoundRect(progressRect, h / 2f, h / 2f, progressPaint)
        }
    }

    fun setText(text: String?) {
        editor.setText(text.orEmpty())
        editor.setSelection(editor.text.length)
    }

    fun text(): String = editor.text.toString()

    fun setHint(hint: CharSequence) {
        editor.hint = hint
    }

    /**
     * true = 当前页走加密 DNS。
     * [description] 是按站点的一句话说明（例如「DoH（国外域名）」），用于无障碍与长按提示。
     */
    fun setSecure(secure: Boolean, description: CharSequence? = null) {
        statusIcon.setImageResource(if (secure) R.drawable.uikit_ic_lock else R.drawable.uikit_ic_globe)
        statusIcon.imageTintList = android.content.res.ColorStateList.valueOf(
            if (secure) context.accentColor() else ContextCompat.getColor(context, R.color.uikit_text_secondary)
        )
        statusIcon.contentDescription = description
            ?: if (secure) "加密 DNS 已生效" else "系统 DNS"
    }

    /** 首页搜索框不显示左侧 DNS 图标，保持原版空白搜索框的观感。 */
    fun setLeadingIconVisible(visible: Boolean) {
        statusIcon.visibility = if (visible) VISIBLE else GONE
    }

    fun setActionDescription(description: CharSequence?) {
        actionIcon.contentDescription = description
    }

    fun setActionIcon(resId: Int) {
        actionIcon.setImageResource(resId)
    }

    fun setProgress(value: Int) {
        progress = value.coerceIn(0, 100)
        invalidate()
    }

    /**
     * 浏览器地址覆盖条样式，照原版 `view_pop_web_input.xml`：
     * 30dp 高、15dp 圆角、浅灰底（`#F8F8F8`），输入 14sp，左右图标 28dp。
     *
     * 首页搜索框继续用默认样式（白底 + 2dp 深色描边 + 54dp 高），两者互不影响。
     */
    fun useBrowserInputStyle(fieldColor: Int) {
        background = GradientDrawable().apply {
            cornerRadius = context.dpF(15f).toFloat()
            setColor(fieldColor)
        }
        minimumHeight = context.dpF(30f)
        showProgress = false
        hideActionWhenEmpty = true
        actionIcon.visibility = if (editor.text.isNullOrEmpty()) GONE else VISIBLE
        statusIcon.layoutParams = LayoutParams(context.dpF(16f), context.dpF(16f)).apply {
            marginStart = context.dpF(10f)
        }
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        editor.setPadding(context.dpF(8f), 0, context.dpF(4f), 0)
        // 28dp 的图标即热区，且紧贴输入框右沿：想点行尾定位光标总落在图标上（UI 复核）。
        // 视觉图标仍是 18dp，可点区 40×30dp（字段高度），两个图标互斥显示所以不会重叠。
        clearIcon.layoutParams = LayoutParams(context.dpF(40f), context.dpF(30f))
        clearIcon.setPadding(context.dpF(11f), context.dpF(6f), context.dpF(11f), context.dpF(6f))
        actionIcon.layoutParams = LayoutParams(context.dpF(40f), context.dpF(30f))
        actionIcon.setPadding(context.dpF(11f), context.dpF(6f), context.dpF(11f), context.dpF(6f))
    }

    fun focusEditor() {
        editor.isFocusable = true
        editor.isFocusableInTouchMode = true
        // WebView 在前台时普通 requestFocus() 可能被触摸模式拒绝；触摸聚焦才是用户点地址栏的路径。
        editor.requestFocusFromTouch()
        editor.setSelection(editor.text.length)
        showEditorKeyboard(8)
    }

    private fun showEditorKeyboard(attempts: Int) {
        editor.postDelayed({
            if (attempts <= 0 || !editor.hasFocus() || !editor.isShown || !editor.isAttachedToWindow) {
                return@postDelayed
            }
            val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            imm?.showSoftInput(editor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            // 冷启动首页 / WebView 刚失去焦点时 window 可能尚未拿到输入法连接；短的有限重试
            // 只对仍持有焦点的输入框生效，用户点进网页或收起键盘后会立即停止。
            if (attempts > 1) showEditorKeyboard(attempts - 1)
        }, if (attempts == 8) 80L else 140L)
    }

    fun clearFocusCompat() {
        editor.clearFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(editor.windowToken, 0)
    }
}
