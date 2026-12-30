package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.settings.SettingsSurface
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.onAccentColor
import cn.olfact.core.uikit.roundedBg

/**
 * 日志页：读 [AppLog] 的环形缓冲，支持按级别过滤 / 清空 / 复制。
 *
 * 视觉与设置子页统一：PageHeader + 筛选条 + 白卡片列表；夜间不再出现
 * 「浅色胶囊 + 白字」这种对比度不够的选中态（旧实现直接用 bg_chip_dark + white）。
 */
class LogFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private var minLevel = AppLog.Level.DEBUG
    private val renderHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val renderRunnable = Runnable { render() }
    /** 用户正在长按选中/复制日志时暂停自动重绘：每 200ms 重建会把选区打掉。 */
    private var pendingRender = false
    private val selectionCheck = object : Runnable {
        override fun run() {
            if (hasTextSelection()) {
                renderHandler.postDelayed(this, 400)
            } else if (pendingRender) {
                pendingRender = false
                render()
            }
        }
    }
    private val listener: () -> Unit = {
        // 日志写入可能很频繁：200ms 合并一次重绘
        renderHandler.removeCallbacks(renderRunnable)
        renderHandler.postDelayed(renderRunnable, 200)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "运行日志"
        b.header.onBack = { Nav.pop() }
        // 默认过滤级别来自「开发者选项 → 日志级别」；页内点击仍可临时切换。
        minLevel = SettingsSurface.parseLogLevel(AppSettings.get(K.LOG_LEVEL))
        b.header.addAction(R.drawable.ic_trash, "清空") { confirmClear() }
        AppLog.observe(listener)
        render()
    }

    private fun confirmClear() {
        if (AppLog.all().isEmpty()) {
            Nav.toast("运行日志已经是空的")
            return
        }
        Dialogs.confirm(
            requireContext(),
            "清空运行日志",
            "将清空当前进程内的全部运行日志（共 ${AppLog.all().size} 条），不影响网页请求日志。",
            danger = true,
            positiveLabel = "清空"
        ) {
            AppLog.clear()
            render()
        }
    }

    private fun render() {
        val b = binding ?: return
        if (hasTextSelection()) {
            // 正在选中文本：记下待刷新，等选区结束后再补一次，避免每 200ms 重建打断复制。
            pendingRender = true
            renderHandler.removeCallbacks(selectionCheck)
            renderHandler.postDelayed(selectionCheck, 400)
            return
        }
        val ctx = requireContext()
        b.content.removeAllViews()

        val all = AppLog.all()
        val list = all.filter {
            when (minLevel) {
                AppLog.Level.DEBUG -> true
                AppLog.Level.INFO -> it.level != AppLog.Level.DEBUG
                AppLog.Level.WARN -> it.level == AppLog.Level.WARN || it.level == AppLog.Level.ERROR
                AppLog.Level.ERROR -> it.level == AppLog.Level.ERROR
            }
        }.take(200)

        // 筛选条：选中态用主题色胶囊 + 反色文字（日/夜都可读），未选中用 soft 胶囊。
        val filters = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listOf(
            "全部" to AppLog.Level.DEBUG,
            "常规" to AppLog.Level.INFO,
            "警告" to AppLog.Level.WARN,
            "错误" to AppLog.Level.ERROR
        ).forEach { (label, level) ->
            val selected = level == minLevel
            filters.addView(TextView(ctx).apply {
                text = label
                gravity = Gravity.CENTER
                setPadding(ctx.dpF(14f), 0, ctx.dpF(14f), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(
                    if (selected) ctx.onAccentColor()
                    else ContextCompat.getColor(ctx, R.color.text_secondary)
                )
                if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = roundedBg(
                    if (selected) ctx.accentColor() else ContextCompat.getColor(ctx, R.color.soft),
                    16f
                )
                setOnClickListener {
                    if (minLevel != level) {
                        minLevel = level
                        render()
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ctx.dpF(34f)).apply { marginEnd = ctx.dpF(8f) })
        }
        b.content.addView(filters)
        b.content.addView(note(
            "共 ${all.size} 条 · 当前显示 ${list.size} 条" + if (all.size > list.size) "（最多显示最近 200 条）" else ""
        ))

        if (list.isEmpty()) {
            b.content.addView(sectionTitle("日志（空）"))
            b.content.addView(note(
                if (all.isEmpty()) "暂无日志。浏览、下载、脚本操作会写到这里。"
                else "当前级别下没有日志；切到「全部」或降低「开发者选项 → 日志级别」再看。"
            ))
            return
        }

        b.content.addView(sectionTitle("日志"))
        val group = SettingGroup(ctx)
        list.forEach { e ->
            group.addPlain(TextView(ctx).apply {
                text = "${e.time()}  ${e.level.name.first()}  [${e.tag}]  ${e.message}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(ctx, when (e.level) {
                    AppLog.Level.ERROR -> R.color.danger
                    AppLog.Level.WARN -> R.color.settings_text_primary
                    else -> R.color.text_secondary
                }))
                setLineSpacing(0f, 1.35f)
                setPadding(ctx.dpF(20f), ctx.dpF(8f), ctx.dpF(20f), ctx.dpF(8f))
                setTextIsSelectable(true)
            })
        }
        b.content.addView(group)
        cardBottomMargin(group)
        b.content.addView(note("日志只保存在进程内（环形 300 条），退出应用即清空；长按可复制单条内容。"))
    }

    /** 当前页面是否有 TextView 正处于文本选中态。 */
    private fun hasTextSelection(): Boolean {
        val root = binding?.content ?: return false
        fun scan(view: View): Boolean {
            if (view is TextView && view.hasSelection()) return true
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    if (scan(view.getChildAt(i))) return true
                }
            }
            return false
        }
        return scan(root)
    }

    override fun onDestroyView() {
        AppLog.unobserve(listener)
        renderHandler.removeCallbacks(renderRunnable)
        renderHandler.removeCallbacks(selectionCheck)
        pendingRender = false
        binding = null
        super.onDestroyView()
    }
}
