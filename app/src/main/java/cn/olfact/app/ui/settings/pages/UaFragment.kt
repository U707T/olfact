package cn.olfact.app.ui.settings.pages

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.UaSettings
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.R
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.sheetCard
import cn.olfact.web.browser.UaManager

/**
 * UA 切换：Via 式简洁切换页（一级面板页外壳 [SheetPageView]）。
 *
 * 一屏只做三件事：
 * 1. 预设列表（[UaSettings.presets]）：点一下立即生效，右侧勾选标出当前项；
 *    「自定义」打开带校验的输入框，保存后选中自定义；
 * 2. 「按站点设置」入口：跳到 [SiteConfigsFragment]，站点级 UA 优先于这里的全局预设；
 * 3. 「当前 UA」卡片：展示当前生效的完整 UA（可选中复制）与预设短标签，底部一句说明刷新/覆盖规则。
 *
 * 数据读写统一走 [UaSettings]（内部同步旧键 `web.desktop`，并置
 * [cn.olfact.app.data.RuntimeFlags.reloadPagesOnResume]），所以返回浏览器时当前页面会自动刷新。
 * 页面本身不持有任何状态：每次渲染都从设置读取，避免与设置页/备份恢复后的值不一致。
 */
class UaFragment : Fragment() {

    private var page: SheetPageView? = null
    private var content: LinearLayout? = null

    /** 首次 onResume 紧跟 onViewCreated，不需要重复渲染（避免首屏建两遍视图）。 */
    private var renderedOnce = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "UA 切换"
        sheet.onBack = { Nav.pop() }
        // 与设置首页一致：整页唯一出口不能只有顶部遮罩，「返回」给视觉与读屏用户一个明确落点。
        sheet.header.addTextAction("返回") { Nav.pop() }

        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.uikit_page_bg))
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, ctx.dpF(24f))
        }
        scroll.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        sheet.body.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        content = column
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render()
        renderedOnce = true
    }

    /** 从「按站点设置」或外部设置页返回时重读一次（备份恢复/旧键变化后也能看到真实状态）。 */
    override fun onResume() {
        super.onResume()
        if (page == null) return
        if (!renderedOnce) {
            renderedOnce = true
            return
        }
        render()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val column = content ?: return
        val ctx = requireContext()
        column.removeAllViews()
        val selected = UaSettings.currentPreset()

        column.addView(presetCard(ctx, selected), cardLp(ctx, first = true))
        column.addView(siteCard(ctx), cardLp(ctx))
        column.addView(currentUaCard(ctx), cardLp(ctx))
        column.addView(footer(ctx), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(12f)
            marginStart = ctx.dpF(15f)
            marginEnd = ctx.dpF(15f)
        })
    }

    /** 预设卡片：每行 16sp 标题 + 12.5sp 说明，右侧勾选（自定义未选中时显示箭头）。 */
    private fun presetCard(ctx: Context, selected: String): LinearLayout {
        val card = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // 让行按压波纹被卡片 8dp 圆角裁切。
            clipToOutline = true
        }
        UaSettings.presets.forEachIndexed { index, preset ->
            card.addView(presetRow(ctx, preset, preset.id == selected))
            if (index < UaSettings.presets.lastIndex) {
                card.addView(
                    divider(ctx),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    ).apply {
                        marginStart = ctx.dpF(15f)
                        marginEnd = ctx.dpF(15f)
                    }
                )
            }
        }
        return card
    }

    private fun presetRow(ctx: Context, preset: UaManager.Preset, selected: Boolean): LinearLayout {
        val customMissing = preset.id == UaManager.PRESET_CUSTOM && selected &&
            AppSettings.get(K.WEB_CUSTOM_UA).isBlank()
        val summary = if (customMissing) "尚未填写，当前回落为系统 UA；点此填写" else preset.summary
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(56f)
            setPadding(ctx.dpF(15f), ctx.dpF(9f), ctx.dpF(12f), ctx.dpF(9f))
            background = ContextCompat.getDrawable(ctx, R.drawable.uikit_ripple_row)
            isClickable = true
            isFocusable = true
            isSelected = selected
            tag = "ua-preset-${preset.id}"
            contentDescription = if (selected) "${preset.label}，已选中" else preset.label
            setOnClickListener { onPresetClicked(preset) }
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(
            TextView(ctx).apply {
                text = preset.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(
                    if (selected) ctx.accentTextColor()
                    else ContextCompat.getColor(ctx, R.color.uikit_sheet_title)
                )
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        texts.addView(
            TextView(ctx).apply {
                text = summary
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, ctx.dpF(2f), 0, 0)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        // 右侧固定 22dp 槽位：勾选/箭头/占位，保证所有行的标题右边界一致。
        val trailing: View = when {
            selected -> ImageView(ctx).apply {
                setImageResource(R.drawable.uikit_ic_check)
                imageTintList = ColorStateList.valueOf(
                ctx.accentTextColor()
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "已选中"
                tag = "ua-check-${preset.id}"
            }
            preset.id == UaManager.PRESET_CUSTOM -> ImageView(ctx).apply {
                setImageResource(R.drawable.uikit_ic_chevron_right)
                imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.uikit_sheet_hint)
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "填写自定义 UA"
            }
            else -> Space(ctx)
        }
        row.addView(
            trailing,
            LinearLayout.LayoutParams(ctx.dpF(22f), ctx.dpF(22f)).apply { marginStart = ctx.dpF(8f) }
        )
        return row
    }

    /** 「按站点设置」：站点自定义 UA > 站点 UA 预设 > 全局 UA 切换。 */
    private fun siteCard(ctx: Context): LinearLayout {
        val card = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(56f)
            setPadding(ctx.dpF(15f), ctx.dpF(9f), ctx.dpF(12f), ctx.dpF(9f))
            background = ContextCompat.getDrawable(ctx, R.drawable.uikit_ripple_row)
            isClickable = true
            isFocusable = true
            tag = "ua-site-settings"
            contentDescription = "按站点设置"
            setOnClickListener { Nav.push(SiteConfigsFragment.newInstance()) }
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(
            TextView(ctx).apply {
                text = "按站点设置"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_title))
                includeFontPadding = false
                maxLines = 1
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        texts.addView(
            TextView(ctx).apply {
                text = "为单个网站指定 UA；站点设置优先于这里的全局预设"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
                includeFontPadding = false
                maxLines = 2
                setPadding(0, ctx.dpF(2f), 0, 0)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(
            ImageView(ctx).apply {
                setImageResource(R.drawable.uikit_ic_chevron_right)
                imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.uikit_sheet_hint)
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
            },
            LinearLayout.LayoutParams(ctx.dpF(22f), ctx.dpF(22f)).apply { marginStart = ctx.dpF(8f) }
        )
        card.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return card
    }

    /** 「当前 UA」卡片：预设短标签 + 完整 UA（可选中复制）。 */
    private fun currentUaCard(ctx: Context): LinearLayout {
        val card = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
            setPadding(ctx.dpF(15f), ctx.dpF(12f), ctx.dpF(15f), ctx.dpF(13f))
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            TextView(ctx).apply {
                text = "当前 UA"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_title))
                includeFontPadding = false
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        head.addView(
            TextView(ctx).apply {
                text = UaSettings.currentLabel()
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ctx.accentTextColor())
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.END
                tag = "ua-current-label"
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = ctx.dpF(8f) }
        )
        card.addView(
            head,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            TextView(ctx).apply {
                text = UaSettings.effectiveUa(ctx)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_text_secondary))
                typeface = Typeface.MONOSPACE
                includeFontPadding = false
                setLineSpacing(0f, 1.25f)
                // 长 UA 换行展示；可长按选中复制。
                setTextIsSelectable(true)
                tag = "ua-current-ua"
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dpF(8f) }
        )
        return card
    }

    private fun footer(ctx: Context): TextView = TextView(ctx).apply {
        text = "选择后立即生效；返回浏览器时当前页面会自动刷新。\n" +
            "已按站点设置的 UA 优先于这里的全局预设：站点自定义 UA > 站点 UA 预设 > 全局 UA 切换。"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
        includeFontPadding = false
        setLineSpacing(0f, 1.35f)
        tag = "ua-footer"
    }

    private fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ContextCompat.getColor(ctx, R.color.uikit_divider))
    }

    /** 卡片外边距与一级面板页一致：左右 5dp、上 6dp、首张卡上 6dp。 */
    private fun cardLp(ctx: Context, first: Boolean = false): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(if (first) 6f else 6f)
            marginStart = ctx.dpF(5f)
            marginEnd = ctx.dpF(5f)
        }

    // ------------------------------------------------------------------ 交互

    private fun onPresetClicked(preset: UaManager.Preset) {
        if (preset.id == UaManager.PRESET_CUSTOM) {
            showCustomDialog()
            return
        }
        // 立即生效：写预设键 + 同步旧桌面开关 + 置刷新标记。
        UaSettings.select(preset.id)
        render()
        Nav.toast("已切换为「${preset.label}」，返回页面刷新后生效")
    }

    /** 自定义 UA：非空、最长 1024 字符、不允许换行/控制字符；保存即选中自定义。 */
    private fun showCustomDialog() {
        val ctx = requireContext()
        Dialogs.inputValidated(
            context = ctx,
            title = "自定义 UA",
            initial = AppSettings.get(K.WEB_CUSTOM_UA),
            hint = "粘贴或输入完整 UA，例如 Mozilla/5.0 (Linux; Android 14; Pixel 8) …",
            multiline = true,
            validate = { raw -> validateCustomUa(raw) },
            onConfirm = { raw ->
                UaSettings.select(UaManager.PRESET_CUSTOM, normalizeCustomUa(raw))
                if (isAdded && page != null) {
                    render()
                    Nav.toast("已应用自定义 UA，返回页面刷新后生效")
                }
            }
        )
    }

    override fun onDestroyView() {
        page = null
        content = null
        renderedOnce = false
        super.onDestroyView()
    }
}

/** 自定义 UA 最大长度（与 Via 式输入上限一致，留足完整 UA 的空间）。 */
internal const val MAX_CUSTOM_UA_LENGTH = 1024

/**
 * 校验自定义 UA 输入。
 *
 * 允许空格、括号、分号等 UA 常见字符；只拦空值、超长与换行/控制字符。
 * @return null 表示通过；否则是展示在输入框上的错误文案。
 */
internal fun validateCustomUa(raw: String): String? {
    val text = raw.trim()
    return when {
        text.isEmpty() -> "请输入 UA"
        text.length > MAX_CUSTOM_UA_LENGTH -> "UA 不能超过 $MAX_CUSTOM_UA_LENGTH 个字符"
        text.any { it.isISOControl() } -> "UA 不能包含换行或控制字符"
        else -> null
    }
}

/** 保存前只去掉首尾空白，保留 UA 内部的空格/括号/分号。 */
internal fun normalizeCustomUa(raw: String): String = raw.trim()
