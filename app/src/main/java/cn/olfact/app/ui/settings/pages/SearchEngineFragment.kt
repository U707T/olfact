package cn.olfact.app.ui.settings.pages

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.R as CoreR
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.sheetCard
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 搜索引擎管理（一级设置页，原版 `SearchEngineMagActivity`，审计 P2-15）。
 *
 * 能力：
 * - 列表展示名称 / 模板 / 默认标记；点按编辑，长按「编辑 / 上移 / 下移 / 设为默认 / 删除」；
 * - 页头「添加」新增自定义引擎；编辑弹窗字段：名称、搜索 URL（必须含 `%s` 且 http/https）、
 *   分组与颜色（可留空）；
 * - 删除最后一个引擎时拒绝并提示；删除默认引擎后由 [SearchEngines.save] 自动把第一条设为默认；
 * - 数据落 `ui.search_engines` + `ui.search_engine`，返回后设置页（onResume 重画）与
 *   地址栏引擎切换条（每次展开时重建）立即读到新列表。
 *
 * 打开时会调用 [SearchEngines.ensureMigrated]，把旧版 `ui.search_custom` 一次性迁移成列表里的
 * 「自定义」引擎，之后由本页统一管理。
 */
class SearchEngineFragment : Fragment() {

    private var page: SheetPageView? = null
    private var content: LinearLayout? = null

    /** 首次 onResume 紧跟 onViewCreated，避免首屏渲染两遍。 */
    private var renderedOnce = false
    /** 当前分组筛选；null = 全部。 */
    private var selectedGroup: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "搜索引擎"
        sheet.header.addTextAction("添加") { showEditor(null) }
        sheet.onBack = { Nav.pop() }

        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(ctx, CoreR.color.uikit_page_bg))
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
        // 旧版单条自定义模板 → 列表里的一条「自定义」引擎（只迁移一次）。
        SearchEngines.ensureMigrated()
        render()
        renderedOnce = true
    }

    override fun onResume() {
        super.onResume()
        if (page == null) return
        if (!renderedOnce) {
            renderedOnce = true
            return
        }
        render()
    }

    override fun onDestroyView() {
        page = null
        content = null
        renderedOnce = false
        super.onDestroyView()
    }

    // ------------------------------------------------------------------ 列表

    private fun render() {
        val column = content ?: return
        val ctx = requireContext()
        column.removeAllViews()
        val engines = SearchEngines.all
        val defaultId = SearchEngines.defaultId()
        val groups = engines.mapNotNull { it.group.trim().takeIf(String::isNotEmpty) }.distinct()
        if (selectedGroup != null && selectedGroup !in groups) selectedGroup = null
        if (groups.isNotEmpty()) {
            column.addView(groupBar(ctx, groups), groupLp(ctx))
        }
        val visible = selectedGroup?.let { g -> engines.filter { it.group.trim() == g } } ?: engines
        column.addView(listCard(ctx, visible, defaultId), cardLp(ctx))
        column.addView(footer(ctx), footerLp(ctx))
    }

    /** 原版搜索引擎管理的「分组切换条」：全部 + 已配置分组，横向可滚动。 */
    private fun groupBar(ctx: Context, groups: List<String>): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(6f), 0, ctx.dpF(6f), 0)
            tag = "search-group-bar"
        }
        (listOf(null) + groups).forEach { group ->
            val selected = selectedGroup == group
            row.addView(TextView(ctx).apply {
                text = group ?: "全部"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (selected) CoreR.color.uikit_text_accent else CoreR.color.uikit_sheet_hint
                    )
                )
                gravity = Gravity.CENTER
                setPadding(ctx.dpF(14f), ctx.dpF(7f), ctx.dpF(14f), ctx.dpF(7f))
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dpF(16f).toFloat()
                    if (selected) {
                        setColor(0x1A2F6BFF)
                        setStroke(max(1, ctx.dpF(0.8f)), ContextCompat.getColor(ctx, CoreR.color.uikit_text_accent))
                    }
                }
                isClickable = true
                isFocusable = true
                tag = "search-group-${group ?: "all"}"
                contentDescription = if (selected) "分组 ${group ?: "全部"}，已选中" else "分组 ${group ?: "全部"}"
                setOnClickListener {
                    selectedGroup = group
                    render()
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = ctx.dpF(8f) })
        }
        return android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun groupLp(ctx: Context) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        topMargin = ctx.dpF(8f)
        bottomMargin = ctx.dpF(4f)
    }

    private fun listCard(
        ctx: Context,
        engines: List<SearchEngines.Engine>,
        defaultId: String
    ): LinearLayout {
        val card = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
        }
        engines.forEachIndexed { index, engine ->
            card.addView(engineRow(ctx, engine, engine.id == defaultId))
            if (index < engines.lastIndex) card.addView(divider(ctx), dividerLp(ctx))
        }
        return card
    }

    private fun engineRow(ctx: Context, engine: SearchEngines.Engine, isDefault: Boolean): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(56f)
            setPadding(ctx.dpF(15f), ctx.dpF(9f), ctx.dpF(12f), ctx.dpF(9f))
            background = ContextCompat.getDrawable(ctx, CoreR.drawable.uikit_ripple_row)
            isClickable = true
            isFocusable = true
            tag = "search-engine-${engine.id}"
            contentDescription = buildString {
                append(engine.name)
                if (isDefault) append("，默认引擎")
                append("，长按可排序或删除")
            }
            setOnClickListener { showEditor(engine) }
            setOnLongClickListener {
                showActions(engine)
                true
            }
        }

        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            TextView(ctx).apply {
                text = engine.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(ctx, CoreR.color.uikit_sheet_title))
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (isDefault) {
            head.addView(
                TextView(ctx).apply {
                    text = "默认"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(ContextCompat.getColor(ctx, CoreR.color.uikit_text_accent))
                    includeFontPadding = false
                    setPadding(ctx.dpF(6f), ctx.dpF(1f), ctx.dpF(6f), ctx.dpF(1f))
                    background = GradientDrawable().apply {
                        cornerRadius = ctx.dpF(8f).toFloat()
                        setStroke(max(1, ctx.dpF(0.7f)), ContextCompat.getColor(ctx, CoreR.color.uikit_text_accent))
                    }
                    tag = "search-default-badge-${engine.id}"
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = ctx.dpF(6f) }
            )
        }
        texts.addView(
            head,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        texts.addView(
            TextView(ctx).apply {
                text = engine.template
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(ctx, CoreR.color.uikit_sheet_hint))
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, ctx.dpF(2f), 0, 0)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        val meta = metaLine(engine)
        if (meta.isNotEmpty()) {
            texts.addView(
                TextView(ctx).apply {
                    text = meta
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTextColor(ContextCompat.getColor(ctx, CoreR.color.uikit_sheet_hint))
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, ctx.dpF(2f), 0, 0)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        // 颜色可选：只作为列表里的小圆点提示，不影响搜索行为。
        parseColor(engine.color)?.let { color ->
            row.addView(
                View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                    }
                    contentDescription = null
                },
                LinearLayout.LayoutParams(ctx.dpF(10f), ctx.dpF(10f)).apply {
                    marginStart = ctx.dpF(8f)
                }
            )
        }
        row.addView(
            ImageView(ctx).apply {
                setImageResource(CoreR.drawable.uikit_ic_chevron_right)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, CoreR.color.uikit_sheet_hint)
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
            },
            LinearLayout.LayoutParams(ctx.dpF(22f), ctx.dpF(22f)).apply { marginStart = ctx.dpF(8f) }
        )
        return row
    }

    private fun metaLine(engine: SearchEngines.Engine): String {
        val parts = ArrayList<String>(2)
        if (engine.group.isNotBlank()) parts += "分组：${engine.group}"
        if (engine.color.isNotBlank()) parts += "颜色：${engine.color}"
        return parts.joinToString(" · ")
    }

    private fun parseColor(raw: String): Int? {
        val color = SearchEngines.normalizeColor(raw) ?: return null
        if (color.isBlank()) return null
        return runCatching { android.graphics.Color.parseColor(color) }.getOrNull()
    }

    private fun footer(ctx: Context): TextView = TextView(ctx).apply {
        text = "点按条目编辑；长按可上移 / 下移、设为默认或删除。\n" +
            "搜索网址必须包含 %s（关键词占位符），且为 http/https 地址；分组与颜色可留空。\n" +
            "至少保留一个搜索引擎；删除默认引擎后会自动把列表第一个设为默认。"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(ContextCompat.getColor(ctx, CoreR.color.uikit_sheet_hint))
        includeFontPadding = false
        setLineSpacing(0f, 1.35f)
        tag = "search-engine-footer"
    }

    private fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ContextCompat.getColor(ctx, CoreR.color.uikit_divider))
    }

    private fun dividerLp(ctx: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            max(1, ctx.dpF(0.5f))
        ).apply {
            marginStart = ctx.dpF(15f)
            marginEnd = ctx.dpF(15f)
        }

    private fun cardLp(ctx: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(6f)
            marginStart = ctx.dpF(5f)
            marginEnd = ctx.dpF(5f)
        }

    private fun footerLp(ctx: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(12f)
            marginStart = ctx.dpF(15f)
            marginEnd = ctx.dpF(15f)
        }

    // ------------------------------------------------------------------ 操作

    /** 长按操作菜单：编辑 / 上移 / 下移 / 设为默认 / 删除。 */
    private fun showActions(engine: SearchEngines.Engine) {
        val engines = SearchEngines.all
        val index = engines.indexOfFirst { it.id == engine.id }
        if (index < 0) {
            render()
            return
        }
        val isDefault = engine.id == SearchEngines.defaultId()
        Dialogs.choose(
            requireContext(),
            "「${engine.name}」",
            listOf("编辑", "上移", "下移", "设为默认", "删除"),
            checkedIndex = if (isDefault) 3 else -1
        ) { picked ->
            when (picked) {
                0 -> showEditor(engine)
                1 -> move(engine, -1)
                2 -> move(engine, +1)
                3 -> setDefault(engine)
                4 -> confirmDelete(engine)
            }
        }
    }

    private fun move(engine: SearchEngines.Engine, delta: Int) {
        val engines = SearchEngines.all
        val from = engines.indexOfFirst { it.id == engine.id }
        if (from < 0) {
            render()
            return
        }
        val to = from + delta
        if (to !in engines.indices) {
            Nav.toast(if (delta < 0) "已经在最前面" else "已经在最后面")
            return
        }
        SearchEngines.save(SearchEngines.move(engines, from, to), AppSettings.get(K.SEARCH_ENGINE))
        render()
    }

    private fun setDefault(engine: SearchEngines.Engine) {
        SearchEngines.save(SearchEngines.all, engine.id)
        render()
        Nav.toast("已把「${engine.name}」设为默认引擎")
    }

    private fun confirmDelete(engine: SearchEngines.Engine) {
        val engines = SearchEngines.all
        if (engines.size <= 1) {
            Nav.toast("至少保留一个搜索引擎，无法删除")
            return
        }
        val message = if (engine.id == SearchEngines.defaultId()) {
            "这是当前的默认引擎，删除后会自动把列表第一个设为默认。删除后无法恢复。"
        } else {
            "删除后无法恢复。"
        }
        Dialogs.confirm(
            requireContext(),
            "删除「${engine.name}」",
            message,
            danger = true,
            positiveLabel = "删除"
        ) {
            val next = SearchEngines.delete(SearchEngines.all, engine.id)
            if (next == null) {
                Nav.toast("至少保留一个搜索引擎，无法删除")
                return@confirm
            }
            SearchEngines.save(next, AppSettings.get(K.SEARCH_ENGINE))
            render()
            Nav.toast("已删除「${engine.name}」")
        }
    }

    // ------------------------------------------------------------------ 编辑弹窗

    /**
     * 添加 / 编辑弹窗：[existing] 为 null 表示新增。
     * 三个必填校验（名称非空、URL 含 %s 且 http/https、颜色格式）都直接标在输入框上。
     */
    private fun showEditor(existing: SearchEngines.Engine?) {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.settings_bg_dialog)
            clipToOutline = true
        }
        card.addView(
            TextView(ctx).apply {
                text = if (existing == null) "添加搜索引擎" else "编辑「${existing.name}」"
                setTextSize(
                    TypedValue.COMPLEX_UNIT_PX,
                    resources.getDimension(R.dimen.settings_dialog_title_size_large)
                )
                setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(ctx.dpF(20f), ctx.dpF(16f), ctx.dpF(20f), ctx.dpF(4f))
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val nameEdit = editorField(ctx, card, "名称", existing?.name.orEmpty(), "例如：知乎")
        val urlEdit = editorField(
            ctx,
            card,
            "搜索 URL（含 %s）",
            existing?.template.orEmpty(),
            "https://www.zhihu.com/search?q=%s"
        )
        val groupEdit = editorField(ctx, card, "分组（可留空）", existing?.group.orEmpty(), "例如：常用")
        val colorEdit = editorField(ctx, card, "颜色（可留空）", existing?.color.orEmpty(), "例如：#3B82F6")

        card.addView(editorDivider(ctx))
        var dialogRef: Dialog? = null
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(R.dimen.settings_dialog_button_height)
            )
        }
        buttons.addView(editorButton(ctx, "取消", R.color.settings_text_secondary) { dialogRef?.dismiss() })
        buttons.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                max(1, (resources.displayMetrics.density * 0.5f).roundToInt()),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.settings_divider))
        })
        buttons.addView(editorButton(ctx, "保存", R.color.text_accent) {
            // 局部函数方便用 return 提前结束（只关闭/刷新一次）。
            fun save() {
                val name = nameEdit.text.toString().trim()
                if (name.isEmpty()) {
                    nameEdit.error = "请输入名称"
                    return
                }
                val template = urlEdit.text.toString().trim()
                if (!SearchEngines.isCustomTemplateValid(template)) {
                    urlEdit.error = "必须包含 %s，且为 http/https 搜索网址"
                    return
                }
                val color = SearchEngines.normalizeColor(colorEdit.text.toString())
                if (color == null) {
                    colorEdit.error = "颜色格式应为 #RRGGBB（可留空）"
                    return
                }
                val engines = SearchEngines.all
                if (engines.any { it.id != existing?.id && it.name.equals(name, ignoreCase = true) }) {
                    nameEdit.error = "已有同名搜索引擎"
                    return
                }
                val group = groupEdit.text.toString().trim()
                val next = if (existing == null) {
                    SearchEngines.add(engines, name, template, color, group)
                } else {
                    SearchEngines.update(engines, existing.id, name, template, color, group)
                }
                SearchEngines.save(next, AppSettings.get(K.SEARCH_ENGINE))
                dialogRef?.dismiss()
                if (isAdded && page != null) {
                    render()
                    Nav.toast(if (existing == null) "已添加「$name」" else "已保存「$name」")
                }
            }
            save()
        })
        card.addView(buttons)

        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(
            card,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        dialog.window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        dialog.window?.let { window ->
            window.setDimAmount(0.42f)
            val metrics = resources.displayMetrics
            val width = min((metrics.widthPixels * 0.85f).toInt(), ctx.dpF(420f))
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.CENTER)
            window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
        }
        dialogRef = dialog
        nameEdit.requestFocus()
    }

    /** 弹窗里的一条「小标题 + 输入框」。 */
    private fun editorField(
        ctx: Context,
        card: LinearLayout,
        label: String,
        initial: String,
        hint: String
    ): EditText {
        card.addView(
            TextView(ctx).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_secondary))
                includeFontPadding = false
                setPadding(ctx.dpF(20f), ctx.dpF(8f), ctx.dpF(20f), 0)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        val edit = EditText(ctx).apply {
            setText(initial)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            setPadding(ctx.dpF(20f), ctx.dpF(6f), ctx.dpF(20f), ctx.dpF(6f))
            setSelection(text.length)
        }
        card.addView(
            edit,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return edit
    }

    private fun editorDivider(ctx: Context): View {
        val thickness = max(1, (resources.displayMetrics.density * 0.5f).roundToInt())
        return View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, thickness)
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.settings_divider))
        }
    }

    private fun editorButton(ctx: Context, label: String, colorRes: Int, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.settings_dialog_message_size)
            )
            setTextColor(ContextCompat.getColor(ctx, colorRes))
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = true
            background = ContextCompat.getDrawable(ctx, R.drawable.settings_ripple_dialog_row)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }
}
