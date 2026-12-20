package cn.olfact.app.ui.miniprogram

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.MiniProgram
import cn.olfact.app.data.MiniProgramStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.home.HomeWallpaper
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF

/**
 * 网页小程序（原版 6.82 `22 设置→小程序` = `34 首页第 5 圆入口`，两屏逐项相同）。
 *
 * 原版这一页是 hiker 规则运行时的小程序面板（小程序列表 / 剪贴板口令导入 /
 * 新增小程序规则 / 小程序订阅 …）。olfact 没有该运行时，本版本提供**真实可用**的等价物：
 * 常用网页收藏成小程序，点按用内置浏览器打开，长按编辑/删除，页头「添加」新增。
 *
 * 外壳复用 [SheetPageView]（与网页插件 / 书签 / 历史同一种面板页），列表是设置页同款
 * 10dp 圆角白卡 + 行分隔线：每行 36dp 彩色圆 + 名称 + 网址。
 */
class MiniProgramsFragment : Fragment() {

    private var listHost: LinearLayout? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val page = SheetPageView(ctx).apply {
            header.title = "网页小程序"
            onBack = { Nav.pop() }
        }
        page.header.addTextAction("添加") { edit(null) }
        page.body.setPadding(0, ctx.dpF(8f), 0, ctx.dpF(8f))

        val scroll = ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        val host = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(
            host,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        page.body.addView(
            scroll,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        listHost = host
        return page
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        // 从浏览器/编辑弹窗回来时列表可能变了：重读一次（与历史页/插件页同做法）。
        render()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val host = listHost ?: return
        val ctx = requireContext()
        host.removeAllViews()
        val items = MiniProgramStore.all(ctx)
        if (items.isEmpty()) {
            host.addView(emptyState(ctx))
            return
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * resources.displayMetrics.density
                setColor(ContextCompat.getColor(ctx, R.color.settings_card_bg))
            }
            clipToOutline = true
        }
        items.forEachIndexed { index, item ->
            if (index > 0) card.addView(divider(ctx))
            card.addView(
                row(ctx, item, index),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        host.addView(card, cardLayoutParams(ctx, topDp = 15))
        host.addView(footer(ctx), cardLayoutParams(ctx, topDp = 16))
    }

    private fun cardLayoutParams(ctx: Context, topDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(topDp.toFloat())
            marginStart = ctx.dpF(15f)
            marginEnd = ctx.dpF(15f)
        }

    /** 一行：彩色圆图标 + 名称 + 网址；点按进浏览器，长按编辑/删除。 */
    private fun row(ctx: Context, item: MiniProgram, index: Int): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(60f)
            setPadding(ctx.dpF(15f), ctx.dpF(8f), ctx.dpF(15f), ctx.dpF(8f))
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
            isFocusable = true
            contentDescription = item.name
        }
        val icon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_globe)
            imageTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(ctx, R.color.card)
            )
            val pad = ctx.dpF(9f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(parseColor(item.iconColor) ?: parseColor(MiniProgramStore.colorFor(index))!!)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(icon, LinearLayout.LayoutParams(ctx.dpF(36f), ctx.dpF(36f)))

        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(ctx).apply {
            text = item.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        texts.addView(TextView(ctx).apply {
            text = item.url
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, ctx.dpF(2f), 0, 0)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = ctx.dpF(12f)
            }
        )

        row.setOnClickListener {
            Nav.openBrowser(item.url, reuseCurrent = true)
        }
        row.setOnLongClickListener {
            showActions(item)
            true
        }
        return row
    }

    private fun divider(ctx: Context): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1)
        ).apply { marginStart = ctx.dpF(63f) }
        setBackgroundColor(ContextCompat.getColor(ctx, R.color.settings_divider))
    }

    /**
     * 空态：原版 hiker 规则运行时不在这版里，文案要说清楚「现在能做什么、原版这里是什么」，
     * 避免用户面对一个空白页以为坏了。
     */
    private fun emptyState(ctx: Context): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(ctx.dpF(32f), ctx.dpF(48f), ctx.dpF(32f), ctx.dpF(24f))
        addView(TextView(ctx).apply {
            text = "还没有小程序"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            gravity = Gravity.CENTER
        })
        addView(TextView(ctx).apply {
            text = "添加常用网页为小程序；原版 hiker 规则运行时不在本版本"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(0, ctx.dpF(10f), 0, 0)
        })
        addView(TextView(ctx).apply {
            text = "点页头「添加」即可收藏一个网址，点条目用浏览器打开。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(0, ctx.dpF(8f), 0, 0)
        })
    }

    private fun footer(ctx: Context): View = TextView(ctx).apply {
        text = "长按条目可编辑或删除；最多 ${MiniProgramStore.MAX} 个。"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, ctx.dpF(16f))
    }

    // ------------------------------------------------------------------ 动作

    private fun showActions(item: MiniProgram) {
        val ctx = requireContext()
        Dialogs.choose(ctx, item.name, listOf("编辑", "删除"), 0) { index ->
            if (index == 0) {
                edit(item)
            } else {
                Dialogs.confirm(
                    ctx,
                    "删除小程序",
                    "删除「${item.name}」？",
                    danger = true,
                    positiveLabel = "删除"
                ) {
                    if (MiniProgramStore.remove(ctx.applicationContext, item.id)) {
                        render()
                        Nav.toast("已删除")
                    } else {
                        Nav.toast("删除失败")
                    }
                }
            }
        }
    }

    private fun edit(item: MiniProgram?) {
        MiniProgramDialog.show(requireContext(), item) { render() }
    }

    private fun parseColor(raw: String): Int? = HomeWallpaper.parseColor(raw)
}

private fun android.content.Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
