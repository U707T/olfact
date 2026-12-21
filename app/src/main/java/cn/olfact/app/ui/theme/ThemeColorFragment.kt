package cn.olfact.app.ui.theme

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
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
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.roundedBg

/** 主题色选择：默认保持原版绿色；其他色卡只更换强调色，点选即时重建并生效。 */
class ThemeColorFragment : Fragment(R.layout.fragment_page) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val b = FragmentPageBinding.bind(view)
        b.header.title = "主题色"
        b.header.onBack = { Nav.pop() }
        render(b)
    }

    private fun render(b: FragmentPageBinding) {
        val ctx = requireContext()
        b.content.removeAllViews()

        val current = ThemePalette.current()
        val hero = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(18f), ctx.dpF(16f), ctx.dpF(18f), ctx.dpF(16f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dpF(20f).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.card))
                setStroke(ctx.dpF(1f).coerceAtLeast(1), ContextCompat.getColor(ctx, R.color.divider))
            }
        }
        hero.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.mj_ic_appearance)
            imageTintList = android.content.res.ColorStateList.valueOf(ctx.accentTextColor())
            background = roundedBg(ctx.accentSoftColor(), 24f)
            setPadding(ctx.dpF(13f), ctx.dpF(13f), ctx.dpF(13f), ctx.dpF(13f))
            contentDescription = null
        }, LinearLayout.LayoutParams(ctx.dpF(50f), ctx.dpF(50f)).apply { marginEnd = ctx.dpF(14f) })
        val copy = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(TextView(ctx).apply {
            text = "当前 · ${current.label}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
        })
        copy.addView(TextView(ctx).apply {
            text = current.description
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            setPadding(0, ctx.dpF(4f), 0, 0)
            includeFontPadding = false
        })
        hero.addView(copy, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        b.content.addView(hero, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(4f) })

        val groupTitle = TextView(ctx).apply {
            text = "选择色卡"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            setPadding(ctx.dpF(4f), ctx.dpF(22f), ctx.dpF(4f), ctx.dpF(10f))
        }
        b.content.addView(groupTitle)

        val grid = GridLayout(ctx).apply { columnCount = 4 }
        ThemePalette.entries.forEachIndexed { index, palette ->
            val cell = themeCell(ctx, palette, palette == current)
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(index % 4, 1f)
                bottomMargin = ctx.dpF(12f)
            }
            grid.addView(cell, lp)
        }
        b.content.addView(grid, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(2f) })

        b.content.addView(TextView(ctx).apply {
            text = "主题色只影响选中状态、进度、链接和强调按钮。默认仍是原版，可随时切回；页面底色与文字不变，日夜模式会自动适配。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            setLineSpacing(0f, 1.45f)
            setPadding(ctx.dpF(4f), ctx.dpF(10f), ctx.dpF(4f), ctx.dpF(12f))
        })
    }

    private fun themeCell(ctx: android.content.Context, palette: ThemePalette, selected: Boolean): View {
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            contentDescription = palette.label + if (selected) "，已选中" else ""
            tag = "theme_color_" + palette.id
            isClickable = true
            isFocusable = true
            minimumHeight = ctx.dpF(94f)
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
        }
        val frame = FrameLayout(ctx)
        frame.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                if (selected) setStroke(ctx.dpF(2f).coerceAtLeast(1), ctx.accentColor())
            }
        }, FrameLayout.LayoutParams(ctx.dpF(62f), ctx.dpF(62f)).apply { gravity = Gravity.CENTER })
        frame.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(ctx, palette.colorRes))
            }
        }, FrameLayout.LayoutParams(ctx.dpF(48f), ctx.dpF(48f)).apply { gravity = Gravity.CENTER })
        if (selected) {
            frame.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.mj_ic_check)
                imageTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(ctx, palette.onColorRes))
                contentDescription = null
            }, FrameLayout.LayoutParams(ctx.dpF(22f), ctx.dpF(22f)).apply { gravity = Gravity.CENTER })
        }
        cell.addView(frame, LinearLayout.LayoutParams(ctx.dpF(62f), ctx.dpF(62f)))
        cell.addView(TextView(ctx).apply {
            text = palette.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(if (selected) ctx.accentTextColor() else ContextCompat.getColor(ctx, R.color.text_primary))
            if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(0, ctx.dpF(5f), 0, 0)
        })
        cell.setOnClickListener {
            if (ThemePalette.current().id == palette.id) return@setOnClickListener
            AppSettings.set(K.THEME_COLOR, palette.id)
            ThemePalette.apply(requireActivity())
            Nav.toast("已切换为${palette.label}")
            requireActivity().recreate()
        }
        return cell
    }
}
