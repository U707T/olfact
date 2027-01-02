package cn.olfact.app.ui.theme

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.dpF

/**
 * 主题色页。
 *
 * 点按色卡先在顶部的样机里**实时预览**：样机用该色卡自己的日/夜配色直接上色，
 * 所以试色不需要重建界面。确认满意后再点「应用」才写入设置并重建 Activity，
 * 避免每试一个颜色整屏就闪一次。「随机预览」会换一个不同的色卡，只预览不应用。
 */
class ThemeColorFragment : Fragment(R.layout.fragment_page) {

    private var page: FragmentPageBinding? = null

    /** 正在预览的色卡；只有点「应用」才会变成当前主题。 */
    private var previewing: ThemePalette = ThemePalette.current()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val b = FragmentPageBinding.bind(view)
        page = b
        b.header.title = "主题色"
        b.header.onBack = { Nav.pop() }
        previewing = ThemePalette.current()
        render(b)
    }

    override fun onDestroyView() {
        page = null
        super.onDestroyView()
    }

    private fun render(b: FragmentPageBinding) {
        val ctx = requireContext()
        b.content.removeAllViews()
        b.content.addView(previewHero(previewing), matchWrap(ctx, top = 4f))

        val heading = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(4f), ctx.dpF(22f), ctx.dpF(4f), ctx.dpF(10f))
        }
        heading.addView(TextView(ctx).apply {
            text = "选择主题"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(R.color.text_secondary))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        heading.addView(TextView(ctx).apply {
            text = "点按预览，确认后应用"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_hint))
        })
        b.content.addView(heading, matchWrap(ctx))

        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val rows = ThemePalette.entries.chunked(2)
        rows.forEachIndexed { rowIndex, pair ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { side, palette ->
                row.addView(swatchCard(palette), sideParams(rowIndex < rows.lastIndex, left = side == 0))
            }
            if (pair.size == 1) row.addView(View(ctx), sideParams(rowIndex < rows.lastIndex, left = false))
            grid.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        b.content.addView(grid, matchWrap(ctx, top = 2f))

        b.content.addView(TextView(ctx).apply {
            text = "主题色只影响选中状态、进度、链接和强调按钮，页面底色与文字不变，日夜模式会自动适配。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            setLineSpacing(0f, 1.45f)
            setPadding(ctx.dpF(4f), ctx.dpF(8f), ctx.dpF(4f), ctx.dpF(12f))
        }, matchWrap(ctx))
    }

    // ------------------------------------------------------------------ 样机预览

    /** 顶部卡片：一个迷你的首页/浏览页样机 + 当前预览的名称与操作按钮。 */
    private fun previewHero(palette: ThemePalette): View {
        val ctx = requireContext()
        val accent = color(palette.colorRes)
        val on = color(palette.onColorRes)
        val soft = color(palette.softRes)
        val secondary = color(R.color.text_secondary)
        val hint = color(R.color.text_hint)

        val hero = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(14f), ctx.dpF(14f), ctx.dpF(14f), ctx.dpF(16f))
            background = round(color(R.color.card), 20f, strokeDp = 1, strokeColor = color(R.color.divider))
        }
        val phone = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(12f), ctx.dpF(10f), ctx.dpF(12f), ctx.dpF(10f))
            background = round(color(R.color.page_bg), 16f)
        }
        phone.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(12f), 0, ctx.dpF(12f), 0)
            background = round(soft, 15f)
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.mj_ic_search)
                imageTintList = ColorStateList.valueOf(accent)
            }, LinearLayout.LayoutParams(ctx.dpF(14f), ctx.dpF(14f)).apply { marginEnd = ctx.dpF(6f) })
            addView(TextView(ctx).apply {
                text = "搜索或输入网址"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(secondary)
                includeFontPadding = false
            })
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, ctx.dpF(30f)
        ))
        phone.addView(mockRow(R.drawable.mj_ic_bookmark, accent, soft, secondary, hint), mockParams(ctx, 9f))
        phone.addView(mockRow(R.drawable.mj_ic_history, accent, soft, secondary, hint), mockParams(ctx, 6f))
        phone.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dpF(9f), 0, 0)
            repeat(5) { index ->
                addView(View(ctx).apply {
                    background = round(if (index == 3) accent else hint, 3f).apply {
                        if (index != 3) alpha = 90
                    }
                }, LinearLayout.LayoutParams(0, ctx.dpF(6f), 1f).apply {
                    if (index < 4) marginEnd = ctx.dpF(6f)
                })
            }
        }, mockParams(ctx, 4f))
        hero.addView(phone, matchWrap(ctx))

        hero.addView(TextView(ctx).apply {
            text = "预览 · ${palette.label}"
            tag = "theme_preview_name"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(color(R.color.text_primary))
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }, matchWrap(ctx, top = 14f))
        hero.addView(TextView(ctx).apply {
            text = palette.description
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(secondary)
            includeFontPadding = false
        }, matchWrap(ctx, top = 3f))

        val usingIt = palette == ThemePalette.current()
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(pill("随机预览", filled = false, accent, on, soft).apply {
            tag = "theme_shuffle"
            setOnClickListener { shuffle() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ctx.dpF(38f)).apply {
            marginEnd = ctx.dpF(8f)
        })
        actions.addView(
            pill(if (usingIt) "正在使用「${palette.label}」" else "应用「${palette.label}」", filled = !usingIt, accent, on, soft).apply {
                tag = "theme_apply"
                setOnClickListener { apply(palette) }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ctx.dpF(38f))
        )
        hero.addView(actions, matchWrap(ctx, top = 14f))
        return hero
    }

    /** 样机里的一行：浅底图标 + 两段文字条。 */
    private fun mockRow(iconRes: Int, accent: Int, soft: Int, secondary: Int, hint: Int): View {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(6f), 0, ctx.dpF(6f), 0)
        }
        row.addView(FrameLayout(ctx).apply {
            background = round(soft, 9f)
            addView(ImageView(ctx).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(accent)
            }, FrameLayout.LayoutParams(ctx.dpF(16f), ctx.dpF(16f), Gravity.CENTER))
        }, LinearLayout.LayoutParams(ctx.dpF(28f), ctx.dpF(28f)).apply { marginEnd = ctx.dpF(10f) })
        val bars = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        bars.addView(View(ctx).apply { background = round(secondary, 2f).apply { alpha = 120 } },
            LinearLayout.LayoutParams(ctx.dpF(112f), ctx.dpF(7f)))
        bars.addView(View(ctx).apply { background = round(hint, 2f).apply { alpha = 100 } },
            LinearLayout.LayoutParams(ctx.dpF(64f), ctx.dpF(6f)).apply { topMargin = ctx.dpF(5f) })
        row.addView(bars, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun pill(text: String, filled: Boolean, accent: Int, on: Int, soft: Int): TextView {
        val ctx = requireContext()
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(ctx.dpF(20f), 0, ctx.dpF(20f), 0)
            if (filled) {
                background = round(accent, 19f)
                setTextColor(on)
            } else {
                background = round(soft, 19f)
                setTextColor(accent)
            }
        }
    }

    private fun shuffle() {
        val next = ThemePalette.entries.filter { it != previewing }.randomOrNull() ?: return
        previewNow(next)
    }

    /** 只改样机与按钮，不写入设置。 */
    private fun previewNow(palette: ThemePalette) {
        previewing = palette
        page?.let { render(it) }
    }

    private fun apply(palette: ThemePalette) {
        if (ThemePalette.current() == palette) {
            Nav.toast("当前已是「${palette.label}」")
            return
        }
        AppSettings.set(K.THEME_COLOR, palette.id)
        ThemePalette.apply(requireActivity())
        Nav.toast("已切换为${palette.label}")
        requireActivity().recreate()
    }

    // ------------------------------------------------------------------ 色卡

    /** 双列色卡：主色 + 浅底双色块、名称和一句话说明；当前主题带勾选标记和强调色描边。 */
    private fun swatchCard(palette: ThemePalette): View {
        val ctx = requireContext()
        val selected = palette == ThemePalette.current()
        val accent = color(palette.colorRes)
        val on = color(palette.onColorRes)
        val soft = color(palette.softRes)

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f))
            background = if (selected) {
                round(color(R.color.card), 16f, strokeDp = 2, strokeColor = ctx.accentColor())
            } else {
                round(color(R.color.card), 16f, strokeDp = 1, strokeColor = color(R.color.divider))
            }
            tag = "theme_color_" + palette.id
            contentDescription = palette.label + if (selected) "，已选中" else ""
            isClickable = true
            isFocusable = true
            setOnClickListener { if (palette != previewing) previewNow(palette) }
        }
        val trio = FrameLayout(ctx)
        trio.addView(View(ctx).apply {
            background = oval(soft)
        }, FrameLayout.LayoutParams(ctx.dpF(30f), ctx.dpF(30f)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            marginStart = ctx.dpF(14f)
        })
        trio.addView(View(ctx).apply {
            background = oval(accent)
        }, FrameLayout.LayoutParams(ctx.dpF(34f), ctx.dpF(34f)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        })
        if (selected) {
            trio.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.mj_ic_check)
                imageTintList = ColorStateList.valueOf(on)
                contentDescription = null
            }, FrameLayout.LayoutParams(ctx.dpF(18f), ctx.dpF(18f)).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                marginStart = ctx.dpF(8f)
            })
        }
        card.addView(trio, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dpF(44f)))

        card.addView(TextView(ctx).apply {
            text = palette.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.text_primary))
            if (selected) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }, matchWrap(ctx, top = 6f))
        card.addView(TextView(ctx).apply {
            text = palette.description
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(color(R.color.text_secondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }, matchWrap(ctx, top = 2f))
        return card
    }

    // ------------------------------------------------------------------ 小工具

    private fun sideParams(hasRowBelow: Boolean, left: Boolean) = LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
    ).also { lp ->
        val ctx = requireContext()
        if (left) lp.marginEnd = ctx.dpF(5f) else lp.marginStart = ctx.dpF(5f)
        if (hasRowBelow) lp.bottomMargin = ctx.dpF(10f)
    }

    private fun mockParams(ctx: Context, top: Float) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = ctx.dpF(top) }

    private fun matchWrap(ctx: Context, top: Float = 0f) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { if (top > 0f) topMargin = ctx.dpF(top) }

    private fun color(resId: Int): Int = ContextCompat.getColor(requireContext(), resId)

    private fun round(color: Int, radiusDp: Float, strokeDp: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = requireContext().dpF(radiusDp).toFloat()
            setColor(color)
            if (strokeDp > 0) setStroke(requireContext().dpF(strokeDp.toFloat()), strokeColor)
        }

    private fun oval(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }
}
