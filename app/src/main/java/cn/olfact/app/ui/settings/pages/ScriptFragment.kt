package cn.olfact.app.ui.settings.pages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.data.ModuleBackends
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.browser.SurfaceCache
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.api.ScriptStore
import cn.olfact.core.api.UserScript
import cn.olfact.core.script.GmBridge
import cn.olfact.core.script.ScriptBundle
import cn.olfact.core.script.ScriptLibraryFilter
import cn.olfact.core.script.ScriptMenuRunner
import cn.olfact.core.script.ScriptMenuStore
import cn.olfact.core.script.ScriptPermissions
import cn.olfact.core.script.ScriptSourceImpl
import cn.olfact.core.script.UrlPatterns
import cn.olfact.core.uikit.NightPalette
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.UiSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 网页插件（脚本）：复刻原版 6.82 `activit_js_list` 的面板页。
 *
 * 结构（规格 `docs/audit/2026-12-19-primary-pages/plugin.md` + 反编译取证）：
 * 遮罩 → 16dp 圆角白面板（顶 = 状态栏 + 86dp）→ 44dp 页头（「网页插件」+「导入」「新增」66×28
 * + 32dp「更多」）→ 独立搜索条（36dp / 8dp 圆角 / hint「搜索插件名、域名」）→ 两列网格列表
 * （容器 #EEF2F5、padding 5dp；条目 8dp 白卡、四边 5dp、minHeight 50dp、两行纯文字）。
 *
 * 原版条目没有图标/版本/开关：启停由整卡底色表达（启用白底、停用 #DFDFDF），切换入口是
 * 长按「请选择操作」菜单（17 项固定顺序，见 [showActions]）。原版没有的次要功能块
 * （注入开关/依赖缓存/菜单命令/导入导出/说明）收进页头「更多」，主列表保持原版形态。
 *
 * 排序：「拖拽排序」→「新增」按钮变「保存排序」→ `ItemTouchHelper` 拖动 → 保存到
 * [ScriptOrderStore]（等价原版 `js_list_order`）。
 *
 * 数据层（`OlfactServices.scriptStore` / `ScriptSourceImpl` / `ScriptLibraryFilter` /
 * `ScriptMenuStore`）沿用现状，只读元数据，正文按 id 取。
 */
class ScriptFragment : Fragment() {

    private var adapter: ScriptCardAdapter? = null
    private var addAction: TextView? = null
    private var query = ""

    /** 全量脚本（未过滤），原版 `allRules`。 */
    private var allRules: List<UserScript> = emptyList()

    /** 排序模式（原版 `isSorting`）：长按只拖动、页头按钮变「保存排序」。 */
    private var sorting = false

    /** 排序草稿完整顺序（不受当前搜索过滤影响）；保存前只在内存中，重建时需随实例状态带回。 */
    private val sortDraftIds = mutableListOf<String>()
    private var savingOrder = false

    /** 正在进行的「检查更新」脚本 id；避免连点造成重复下载/安装。 */
    private val checkingUpdates = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = savedInstanceState ?: return
        query = saved.getString(KEY_QUERY).orEmpty()
        sorting = saved.getBoolean(KEY_SORTING, false)
        sortDraftIds.clear()
        saved.getStringArrayList(KEY_SORT_DRAFT)?.let { sortDraftIds.addAll(it) }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        sheet.header.title = "网页插件"
        // 原版 js_list_bg 面板内 paddingTop=15dp / paddingBottom=10dp；共享外壳没有该能力，
        // 用 body 的内边距等效（body 透明，露出来的是面板白底）。
        sheet.body.setPadding(0, ctx.dp(15), 0, ctx.dp(10))
        // 原版右上角是「插件库」「新增」；olfact 没有内置插件商店，用「导入」占同一个位置
        //（文字按钮 66×28，不缩成图标），「新增」保持在最右。
        sheet.header.addTextAction("导入") { importScript() }
        addAction = sheet.header.addTextAction(if (sorting) SAVE_SORT_LABEL else ADD_LABEL) {
            onAddOrSaveSorting()
        }
        sheet.header.addIconAction(cn.olfact.core.R.drawable.uikit_ic_more, "更多") { showMoreMenu() }

        val search = sheet.searchBelow("搜索插件名、域名", 36, 8)
        search.onQueryChanged = { text ->
            if (text != query) {
                query = text
                if (sorting) renderSortingDraft() else render()
            }
        }
        // 搜索框是代码 new 的 EditText，没有 id，不会自动恢复 View 状态；从 fragment 的
        // query 回填，保证重建后输入框内容和实际过滤条件一致。
        search.input.setText(query)
        if (query.isNotEmpty()) {
            search.input.setSelection(search.input.text.length)
        }

        val rv = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, 2)
            setBackgroundColor(ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_sheet_list_bg))
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // 原版 initView2 明确 setItemAnimator(new DefaultItemAnimator())。
            itemAnimator = DefaultItemAnimator()
        }
        val a = ScriptCardAdapter(
            onOpen = { edit(it) },
            // 排序模式里长按只交给 ItemTouchHelper 拖动（原版 onLongClick 直接 return）。
            onLongPress = { if (!sorting) showActions(it) },
            // 卡片右侧的开关：临时启停脚本不用再长按翻 20 项菜单（UI 复核）。
            onToggle = { script, enabled ->
                if (sorting) {
                    Nav.toast("排序中不能改启停，先保存排序")
                    adapter?.notifyDataSetChanged()
                } else {
                    // 写盘失败时把开关回滚到真实状态，不让界面骗人。
                    if (!toggleScript(script, enabled)) adapter?.notifyDataSetChanged()
                }
            }
        )
        adapter = a
        rv.adapter = a
        ItemTouchHelper(ScriptSortCallback()).attachToRecyclerView(rv)
        sheet.body.addView(
            rv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        sheet.onBack = { onSheetBack() }
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (sorting) {
                        // 排序未保存：先确认（原版 onBackPressed 的「温馨提示」）。
                        confirmExitSorting()
                    } else {
                        isEnabled = false
                        Nav.pop()
                    }
                }
            }
        )
        if (sorting) renderSortingDraft(reload = true) else render()
    }

    override fun onResume() {
        super.onResume()
        // 从浏览器/编辑弹窗回来时状态可能变了：重读一次元数据（与历史页同做法）。
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_QUERY, query)
        outState.putBoolean(KEY_SORTING, sorting)
        if (sorting) outState.putStringArrayList(KEY_SORT_DRAFT, ArrayList(sortDraftIds))
    }

    // ------------------------------------------------------------------ 渲染

    /**
     * 复刻原版 `refreshData()`：重读全量 → 应用 `js_list_order`（没有记录就不排序）→
     * 按搜索框过滤 → `notifyDataSetChanged`。原版**没有空态视图**：列表为空或搜索无结果时
     * 就是一块空白列表底色，这里同样不插入"空列表/无匹配"提示。
     */
    private fun render() {
        val a = adapter ?: return
        // 排序中草稿只存在 adapter/内存里：后台 onResume、下载完成、依赖定时刷新等
        // 不能按旧落盘顺序重排列表，否则“保存排序”保存的会是被覆盖后的顺序。
        if (sorting) return
        val all = OlfactServices.scriptStore?.all().orEmpty()
        allRules = all
        val order = ScriptOrderStore.load()
        a.submit(ScriptLibraryFilter.filter(ScriptOrderStore.sorted(all, order), query))
    }

    /** 排序中重新展示当前草稿（搜索过滤或视图重建后）；不会按持久化旧顺序重排。 */
    private fun renderSortingDraft(reload: Boolean = false) {
        val a = adapter ?: return
        if (!sorting) return
        if (reload) {
            allRules = OlfactServices.scriptStore?.all().orEmpty()
        }
        val ordered = orderedDraft(allRules)
        a.submit(ScriptLibraryFilter.filter(ordered, query))
    }

    /** 用完整草稿顺序排列当前仓库快照；草稿里已删除的跳过，新出现的脚本接在末尾。 */
    private fun orderedDraft(all: List<UserScript>): List<UserScript> {
        if (sortDraftIds.isEmpty()) {
            val ordered = ScriptOrderStore.sorted(all, ScriptOrderStore.load())
            sortDraftIds.addAll(ordered.map { it.id })
            return ordered
        }
        val byId = all.associateBy { it.id }
        val ordered = ArrayList<UserScript>(all.size)
        val seen = HashSet<String>(all.size)
        for (id in sortDraftIds) {
            val script = byId[id] ?: continue
            if (seen.add(id)) ordered.add(script)
        }
        val remaining = all.filter { it.id !in seen }
        if (remaining.isNotEmpty()) {
            ordered.addAll(ScriptOrderStore.sorted(remaining, ScriptOrderStore.load()))
        }
        sortDraftIds.clear()
        sortDraftIds.addAll(ordered.map { it.id })
        return ordered
    }

    /** 页头按钮二态（原版同一个 button：文字「新增」/「保存排序」）。 */
    private fun onAddOrSaveSorting() {
        if (!sorting) edit(null) else saveSorting()
    }

    private fun setAddLabel(label: String) {
        addAction?.text = label
    }

    /**
     * 保存排序（原版 `lambda$initView2$1`）：
     * 搜索过滤中拒绝 → 按钮复原 → 按当前显示顺序写 `id -> index+1` → Toast → 退出排序模式。
     */
    private fun saveSorting() {
        if (savingOrder || !sorting) return
        val a = adapter ?: return
        if (a.itemCount != allRules.size) {
            Nav.toast("当前正在搜索模式，无法保存排序结果")
            return
        }
        val existingIds = try {
            OlfactServices.scriptStore?.all()?.mapTo(HashSet()) { it.id }
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败，排序未保存：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        if (existingIds == null) {
            Nav.toast("脚本模块未就绪，排序未保存")
            return
        }
        val order = LinkedHashMap<String, Int>(a.itemCount)
        a.items().forEach { script ->
            // 排序期间后台可能删了脚本：只写仍存在的，缺失项自然排到末尾。
            if (script.id in existingIds && !order.containsKey(script.id)) {
                order[script.id] = order.size + 1
            }
        }
        savingOrder = true
        // 用 fragment 的 lifecycleScope：等待落盘期间视图被外链覆盖重建时，保存仍会完成，
        // 成功后再按当前状态复位；失败则保留排序模式和草稿供重试。
        lifecycleScope.launch {
            val result = ScriptOrderStore.saveAndAwait(order)
            savingOrder = false
            result.onSuccess {
                sorting = false
                sortDraftIds.clear()
                setAddLabel(ADD_LABEL)
                Nav.toast("排序结果已保存")
                render()
            }.onFailure { failure ->
                Nav.toast("排序保存失败：${failure.localizedMessage ?: "存储错误"}；当前顺序仍保留，可重试")
            }
        }
    }

    /** 排序模式未保存时返回：原版 confirm 文案，确认后直接退出（不保存）。 */
    private fun confirmExitSorting() {
        if (savingOrder) {
            Nav.toast("正在保存排序，请稍候")
            return
        }
        val ctx = Nav.context() ?: return
        Dialogs.confirm(ctx, "温馨提示", EXIT_SORT_TEXT, positiveLabel = "确定") {
            sorting = false
            sortDraftIds.clear()
            setAddLabel(ADD_LABEL)
            Nav.pop()
        }
    }

    private fun onSheetBack() {
        if (sorting) confirmExitSorting() else Nav.pop()
    }

    // ------------------------------------------------------------------ 长按菜单

    /**
     * 条目长按「请选择操作」：项、位置与顺序严格按原版 `JSListActivity$2.onLongClick` 的 17 项表，
     * 第 5/6 项按启用状态二选一（禁用插件/启用插件、禁用全部/启用全部）。
     *
     * 依赖原版数据/网络层、olfact 没有对应实现的 8 项**保留位置并置灰**（点一下说明原因，不静默失效）：
     * Web编辑（本机 RemoteServerManager）、分享云剪贴板×4（RuleImporter 导入端）、分享插件地址 /
     * 设置静默更新、修改加载时机（原版 pageEnd，olfact 用 @run-at）。
     *
     * 「立即检查更新」已接入真实网络链路：按脚本头里的 `@updateURL`（优先）或 `@downloadURL`
     * 下载并用 `ScriptStore.checkAndInstallUpdate` 比较版本、安装新版（保留原启用状态）。
     * 「设置更新地址」仍置灰：更新地址来自脚本头，olfact 不单独存一份可覆盖的地址。
     *
     * 末尾 3 项是 olfact 增强（原版没有，但现有数据层能真实接入）：复制代码 / 重命名 / 查看信息。
     */
    private fun showActions(script: UserScript) {
        val ctx = Nav.context() ?: return
        val items = ArrayList<ScriptActionsSheet.Item>(20)
        fun available(label: String, action: () -> Unit) {
            items.add(ScriptActionsSheet.Item(label) { action() })
        }
        fun unavailable(label: String, reason: String) {
            items.add(ScriptActionsSheet.Item(label, enabled = false) { Nav.toast(reason) })
        }
        // 1. 编辑插件：原版 startActivity(JSEditActivity, dom=name)。
        available("编辑插件") { edit(script) }
        // 2. Web编辑：原版本机网页编辑器（/ruleEdit#/js?name=…+RemoteServerManager）。
        unavailable("Web编辑", "Web 编辑依赖原版的本机网页编辑服务，olfact 未移植")
        // 3. 外部打开：原版 ShareUtil.findChooserToDeal("file://" + .js 路径)。
        available("外部打开") { openExternal(script) }
        // 4. 分享插件：原版按长度走剪贴板/文件；olfact 统一导出 .user.js 文件（见交付说明）。
        available("分享插件") { exportScript(script) }
        // 5/6. 单个 + 全部启停。
        available(if (script.enabled) "禁用插件" else "启用插件") { toggleScript(script, !script.enabled) }
        available(if (script.enabled) "禁用全部" else "启用全部") { setAllEnabled(!script.enabled) }
        // 7. 删除插件：原版 PromptDialog「温馨提示 / 您是否想要删除{name}下的JS插件？/ 确定删除」。
        available("删除插件") { deleteScript(script) }
        // 8. 拖拽排序。
        available("拖拽排序") { enterSorting() }
        // 9~12. 分享云剪贴板 ×4：原版 RuleImporterManager 的四个导入端。
        listOf("分享云剪贴板", "分享云剪贴板2", "分享云剪贴板5", "分享云剪贴板6").forEach {
            unavailable(it, "云剪贴板依赖原版 RuleImporter 导入端，olfact 没有对应导入协议")
        }
        // 13. 分享插件地址：有 @updateURL/@downloadURL 时给出真实可复制的更新地址。
        val shareUrl = updateUrlOf(script)
        if (shareUrl != null) {
            available("分享插件地址") { shareUpdateUrl(shareUrl) }
        } else {
            unavailable("分享插件地址", "该脚本没有声明 @updateURL / @downloadURL，没有可分享的更新地址")
        }
        // 14. 修改加载时机。
        unavailable("修改加载时机", "olfact 用 @run-at 控制加载时机，没有原版 pageEnd 开关")
        // 15/16. 设置更新地址 / 设置静默更新。
        unavailable("设置更新地址", "更新地址来自脚本头的 @updateURL / @downloadURL，请编辑脚本修改")
        unavailable("设置静默更新", "olfact 没有静默更新链路")
        // 17. 立即检查更新：真实下载 + 版本比较 + 安装。
        if (shareUrl != null) {
            available("立即检查更新") { checkForUpdate(script) }
        } else {
            unavailable("立即检查更新", "该脚本没有声明 @updateURL / @downloadURL，无法检查更新")
        }
        // olfact 增强（原版无）：真实可用的三个动作。
        available("复制代码") { copyCode(script) }
        available("重命名") { renameScript(script) }
        available("查看信息") { showScriptInfo(script) }

        ScriptActionsSheet(ctx).showWith("请选择操作", items)
    }

    /** 进入排序模式（原版「拖拽排序」）：搜索中拒绝，否则确认后按钮变「保存排序」。 */
    private fun enterSorting() {
        val ctx = Nav.context() ?: return
        if (query.isNotBlank()) {
            Nav.toast("当前正在搜索模式，不支持排序")
            return
        }
        Dialogs.confirm(ctx, "温馨提示", SORT_CONFIRM_TEXT, positiveLabel = "确定") {
            val a = adapter ?: return@confirm
            sortDraftIds.clear()
            sortDraftIds.addAll(a.items().map { it.id })
            sorting = true
            setAddLabel(SAVE_SORT_LABEL)
        }
    }

    /** 启停全部（原版「禁用全部 / 启用全部」→ JSManager.enableAllJs + 刷新 + Toast）。 */
    private fun setAllEnabled(enabled: Boolean) {
        val ctx = Nav.context() ?: return
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，状态未更改")
            return
        }
        val initial = try {
            store.all()
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败，无法启停：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        if (initial.isEmpty()) {
            Nav.toast("还没有插件")
            return
        }
        Dialogs.confirm(
            ctx,
            "温馨提示",
            if (enabled) "确定启用全部插件吗？" else "确定禁用全部插件吗？",
            positiveLabel = "确定"
        ) {
            // 确认框可能停留较久（后台下载/恢复会增删脚本），必须以确认时的列表为准；
            // 不能沿用弹框前快照，否则新增项会漏改、被删项会被算作成功。
            val targets = try {
                store.all()
            } catch (failure: Exception) {
                Nav.toast("读取脚本失败，未更改：${failure.localizedMessage ?: "存储错误"}")
                return@confirm
            }
            if (targets.isEmpty()) {
                Nav.toast("脚本已不存在，未更改")
                return@confirm
            }
            targets.forEach { script ->
                try {
                    store.setEnabled(script.id, enabled)
                } catch (_: Exception) {
                    // 逐项异常可能只是写盘失败；下面统一按仓库回读的实际状态统计。
                }
            }
            val after = try {
                store.all()
            } catch (failure: Exception) {
                render()
                Nav.toast("启停已执行，但无法验证结果：${failure.localizedMessage ?: "读取失败"}；请稍后重试")
                return@confirm
            }
            val remainingIds = after.mapTo(HashSet()) { it.id }
            val failed = targets.count { it.id !in remainingIds } + after.count { it.enabled != enabled }
            render()
            val base = if (enabled) "已启用全部插件" else "已禁用全部插件"
            if (failed == 0) Nav.toast(base) else Nav.toast("$base，$failed 个未生效")
        }
    }

    /** @return 状态是否真的写进仓库；false 时调用方需要把界面回滚。 */
    private fun toggleScript(script: UserScript, enabled: Boolean): Boolean {
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，状态未更改")
            return false
        }
        try {
            if (store.all().none { it.id == script.id }) {
                Nav.toast("脚本已不存在，状态未更改")
                return false
            }
            store.setEnabled(script.id, enabled)
            val saved = store.all().firstOrNull { it.id == script.id }
            if (saved?.enabled != enabled) {
                Nav.toast("状态未保存，请重试")
                return false
            }
            // 原版文案：「已启用插件 / 已禁用插件」。
            Nav.toast(if (enabled) "已启用插件" else "已禁用插件")
        } catch (failure: Exception) {
            Nav.toast("更改状态失败：${failure.localizedMessage ?: "存储错误"}")
            return false
        }
        render()
        return true
    }

    /** 原版「删除插件」：标题「温馨提示」、正文「您是否想要删除{name}下的JS插件？」、按钮「确定删除」。 */
    private fun deleteScript(script: UserScript) {
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，未删除")
            return
        }
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            "确定删除「${script.name}」吗？\n\n删除会清除脚本保存的 GM 值。撤销只能恢复脚本及其元数据，不能恢复 GM 值。",
            danger = true,
            positiveLabel = "确定删除"
        ) {
            removeScript(script, store)
        }
    }

    private fun removeScript(script: UserScript, store: ScriptStore) {
        val body = try {
            store.code(script.id)
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败，未删除：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        if (body == null) {
            Nav.toast("脚本正文不可读取，未删除")
            return
        }
        // 开关切换不会整页重绘；删除前重新取一次快照，撤销时才能还原删除时的启用状态。
        var latest = script
        try {
            val current = store.all().firstOrNull { it.id == script.id }
            if (current == null) {
                Nav.toast("脚本已不存在，未删除")
                return
            }
            latest = current
            store.remove(script.id)
            if (store.all().any { it.id == script.id }) {
                Nav.toast("删除未完成，请重试")
                return
            }
        } catch (failure: Exception) {
            Nav.toast("删除失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        render()
        showDeletedScriptUndo(latest, body)
    }

    // ------------------------------------------------------------------ 增强动作（原版没有）

    /** olfact 增强：复制脚本正文到剪贴板（原版对应项是「分享云剪贴板」的导入命令，olfact 无导入协议）。 */
    private fun copyCode(script: UserScript) {
        val ctx = Nav.context() ?: return
        val code = readCode(script) ?: return
        if (code.isBlank()) {
            Nav.toast("插件内容为空！")
            return
        }
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Nav.toast("剪贴板不可用")
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(script.name, code))
        Nav.toast("脚本代码已复制到剪贴板")
    }

    /**
     * olfact 增强：改名。正文带 `==UserScript==` 头时同步改写其中所有 `@name`（没有则补一行），
     * 因为 `ScriptStore.save` 会以头里的 `@name` 覆盖入参名称；无头的裸脚本只改元数据。
     */
    private fun renameScript(script: UserScript) {
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，无法重命名")
            return
        }
        Dialogs.input(requireContext(), "重命名插件", script.name, hint = "插件名称") { raw ->
            // 单行输入也可能被粘贴进换行；不能让它破坏 UserScript 头。
            val name = raw.trim().replace(Regex("[\\r\\n]+"), " ").trim()
            if (name.isEmpty()) {
                Nav.toast("名称不能为空")
                return@input
            }
            if (name == script.name) return@input
            val originalCode = try {
                store.code(script.id)
            } catch (failure: Exception) {
                Nav.toast("读取脚本失败，未重命名：${failure.localizedMessage ?: "存储错误"}")
                return@input
            }
            if (originalCode == null) {
                Nav.toast("脚本正文不存在，未重命名")
                return@input
            }
            try {
                store.save(script.copy(name = name, code = withUserScriptName(originalCode, name)))
            } catch (failure: Exception) {
                Nav.toast("重命名失败：${failure.localizedMessage ?: "存储错误"}")
                return@input
            }
            val saved = store.all().firstOrNull { it.id == script.id }
            render()
            if (saved?.name == name) {
                Nav.toast("已重命名为「$name」")
            } else if (saved == null) {
                Nav.toast("脚本已不存在，重命名未生效")
            } else {
                Nav.toast("重命名未生效：正文 @name 元数据头未能更新")
            }
        }
    }

    /** olfact 增强：只读信息面板（原版没有该项，但都是仓库里已有的真实元数据）。 */
    private fun showScriptInfo(script: UserScript) {
        val code = runCatching { OlfactServices.scriptStore?.code(script.id) }.getOrNull()
        val text = buildString {
            append("名称：").append(script.name).append('\n')
            if (script.version.isNotBlank()) append("版本：").append(script.version).append('\n')
            append("状态：").append(if (script.enabled) "已启用" else "已停用").append('\n')
            append("加载时机：").append(runAtLabel(script)).append('\n')
            append("匹配：\n")
            if (script.matches.isEmpty() && script.includes.isEmpty()) {
                append(if (script.excludes.isEmpty()) {
                    "    （无 @match/@include，全站生效）\n"
                } else {
                    "    （无 @match/@include，除下列 @exclude 外生效）\n"
                })
            }
            if (script.matches.isNotEmpty()) {
                append("@match：\n")
                script.matches.forEach {
                    append("    ").append(it)
                    if (!UrlPatterns.isValidMatchPattern(it)) append("（无效，不会命中）")
                    append('\n')
                }
            }
            if (script.includes.isNotEmpty()) {
                append("@include：\n")
                script.includes.forEach { append("    ").append(it).append('\n') }
            }
            if (script.excludes.isNotEmpty()) {
                append("@exclude：\n")
                script.excludes.forEach { append("    ").append(it).append('\n') }
            }
            append("授权：").append(script.grants.ifEmpty { listOf("（无）") }.joinToString("、")).append('\n')
            append("依赖：@require ").append(script.requires.size)
                .append(" 个 / @resource ").append(script.resources.size).append(" 个\n")
            if (script.sourceUrl.isNotBlank()) append("来源：").append(script.sourceUrl).append('\n')
            updateUrlOf(script)?.let { append("更新地址：").append(it).append('\n') }
            append("正文：").append(code?.length ?: 0).append(" 字符")
        }
        showTextDialog("插件信息", text)
    }

    // ------------------------------------------------------------------ 检查更新

    /** 更新地址：`@updateURL` 优先，其次 `@downloadURL`（来自脚本头，见 UserScriptParser）。 */
    private fun updateUrlOf(script: UserScript): String? {
        val snapshot = runCatching {
            ModuleBackends.scriptStore?.find(script.id)
        }.getOrNull()
        return snapshot?.updateUrl?.takeIf { it.isNotBlank() }
            ?: snapshot?.downloadUrl?.takeIf { it.isNotBlank() }
    }

    private fun shareUpdateUrl(url: String) {
        val ctx = Nav.context() ?: return
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Nav.toast("剪贴板不可用")
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("脚本更新地址", url))
        Nav.toast("更新地址已复制到剪贴板")
    }

    /**
     * 检查单个脚本更新：后台下载 `@updateURL`（优先）或 `@downloadURL`，按版本号比较，
     * 有新版才安装（保留原启用状态）。结果回到主线程提示并重绘列表。
     */
    private fun checkForUpdate(script: UserScript) {
        if (!checkingUpdates.add(script.id)) {
            Nav.toast("正在检查该脚本的更新，请稍候")
            return
        }
        val source = OlfactServices.scripts as? ScriptSourceImpl
        val store = source?.store ?: ModuleBackends.scriptStore
        if (store == null) {
            checkingUpdates.remove(script.id)
            Nav.toast("脚本模块未就绪，无法检查更新")
            return
        }
        val current = try {
            store.find(script.id)
        } catch (failure: Exception) {
            null
        }
        if (current == null) {
            checkingUpdates.remove(script.id)
            Nav.toast("脚本已不存在，无法检查更新")
            return
        }
        if (current.updateUrl.isNullOrBlank() && current.downloadUrl.isNullOrBlank()) {
            checkingUpdates.remove(script.id)
            Nav.toast("该脚本没有声明 @updateURL / @downloadURL，无法检查更新")
            return
        }
        Nav.toast("正在检查「${current.name}」的更新…")
        lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    store.checkAndInstallUpdate(current, GmBridge.defaultClient())
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (failure: Exception) {
                cn.olfact.core.script.ScriptStore.UpdateResult(
                    cn.olfact.core.script.ScriptStore.UpdateStatus.FAILED,
                    failure.localizedMessage ?: "存储错误"
                )
            }
            checkingUpdates.remove(script.id)
            if (!isAdded) return@launch
            when (result.status) {
                cn.olfact.core.script.ScriptStore.UpdateStatus.UPDATED -> {
                    // 新版脚本的菜单命令是旧页面里注册的，清掉避免列表里留下点不动的命令。
                    ScriptMenuStore.shared.clear(script.id)
                    (OlfactServices.scripts as? ScriptSourceImpl)?.prefetchDependencies()
                    render()
                    Nav.toast("已更新「${current.name}」到 ${result.script?.version.orEmpty()}；请刷新页面后生效")
                }
                cn.olfact.core.script.ScriptStore.UpdateStatus.UP_TO_DATE -> {
                    render()
                    Nav.toast("「${current.name}」${result.message.ifBlank { "已是最新版本" }}")
                }
                cn.olfact.core.script.ScriptStore.UpdateStatus.NO_URL -> {
                    Nav.toast("该脚本没有声明 @updateURL / @downloadURL，无法检查更新")
                }
                cn.olfact.core.script.ScriptStore.UpdateStatus.FAILED -> {
                    Nav.toast("检查更新失败：${result.message.ifBlank { "网络或解析错误" }}")
                }
            }
        }
    }

    /** 「更多」→「检查全部更新」：串行检查所有带更新地址的脚本，最后汇总结果。 */
    private fun checkAllForUpdates() {
        val source = OlfactServices.scripts as? ScriptSourceImpl
        val store = source?.store ?: ModuleBackends.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，无法检查更新")
            return
        }
        val targets = store.list().filter { !it.updateUrl.isNullOrBlank() || !it.downloadUrl.isNullOrBlank() }
        if (targets.isEmpty()) {
            Nav.toast("已安装的脚本都没有声明 @updateURL / @downloadURL")
            return
        }
        if (checkingUpdates.isNotEmpty()) {
            Nav.toast("已有更新检查在进行中，请稍候")
            return
        }
        checkingUpdates.addAll(targets.map { it.id })
        Nav.toast("正在检查 ${targets.size} 个脚本的更新…")
        lifecycleScope.launch {
            var updated = 0
            var latest = 0
            var failed = 0
            val client = GmBridge.defaultClient()
            for (target in targets) {
                val current = try {
                    store.find(target.id)
                } catch (_: Exception) {
                    null
                }
                if (current == null) {
                    failed++
                    continue
                }
                val result = try {
                    withContext(Dispatchers.IO) { store.checkAndInstallUpdate(current, client) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    checkingUpdates.clear()
                    throw e
                } catch (failure: Exception) {
                    cn.olfact.core.script.ScriptStore.UpdateResult(
                        cn.olfact.core.script.ScriptStore.UpdateStatus.FAILED,
                        failure.localizedMessage ?: "存储错误"
                    )
                }
                checkingUpdates.remove(target.id)
                when (result.status) {
                    cn.olfact.core.script.ScriptStore.UpdateStatus.UPDATED -> {
                        updated++
                        ScriptMenuStore.shared.clear(target.id)
                    }
                    cn.olfact.core.script.ScriptStore.UpdateStatus.UP_TO_DATE -> latest++
                    else -> failed++
                }
            }
            checkingUpdates.clear()
            if (!isAdded) return@launch
            (OlfactServices.scripts as? ScriptSourceImpl)?.prefetchDependencies()
            render()
            val summary = "检查完成：$updated 个已更新，$latest 个已是最新" +
                if (failed > 0) "，$failed 个失败（无更新地址/网络错误）" else ""
            Nav.toast(if (updated > 0) "$summary；请刷新页面后生效" else summary)
        }
    }

    // ------------------------------------------------------------------ 更多菜单

    /**
     * 页头「更多」：把原版没有的自有能力收进来，主列表只保留原版元素。
     * 原版这里是 32dp `menu_icon`（检查脚本更新）；olfact 用同一个位置放「更多」，
     * 里面的「检查全部更新」逐条走 `@updateURL`/`@downloadURL` 的真实更新链路。
     */
    private fun showMoreMenu() {
        val labels = listOf(
            "注入开关", "脚本依赖", "脚本菜单命令", "检查全部更新", "导入脚本", "导出全部脚本", "实现说明"
        )
        Dialogs.choose(requireContext(), "更多", labels, -1) { index ->
            when (index) {
                0 -> showInjectionSwitches()
                1 -> showDependencies()
                2 -> showMenuCommands()
                3 -> checkAllForUpdates()
                4 -> importScript()
                5 -> exportAll()
                else -> showAboutDialog()
            }
        }
    }

    /** 注入开关：两个 UiSwitch，改完即写 AppSettings（启用 UserScript / GM_* 原生桥）。 */
    private fun showInjectionSwitches() {
        val ctx = requireContext()
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(20), ctx.dp(4), ctx.dp(20), ctx.dp(8))
        }
        fun addRow(title: String, summary: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
            val line = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ctx.dp(10), 0, ctx.dp(10))
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            })
            texts.addView(TextView(ctx).apply {
                text = summary
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
                setPadding(0, ctx.dp(3), 0, 0)
                setLineSpacing(0f, 1.3f)
            })
            line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val sw = UiSwitch(ctx).apply { setChecked(checked, false) }
            sw.onCheckedChange = { on -> onToggle(on) }
            line.addView(sw, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = ctx.dp(12) })
            column.addView(line, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        addRow(
            "启用 UserScript",
            "在匹配页面按 @run-at 注入脚本（默认 document-end）",
            AppSettings.get(K.SCRIPT_ENABLED)
        ) { on ->
            AppSettings.set(K.SCRIPT_ENABLED, on)
            // 脚本是否注入在页面加载时判定：标记回浏览器重载，否则「关了还在跑」。
            RuntimeFlags.reloadPagesOnResume = true
            Nav.toast(if (on) "已启用用户脚本，返回页面刷新后生效" else "已停用用户脚本，返回页面刷新后生效")
        }
        addRow(
            "GM_* 原生桥",
            "允许脚本使用 GM_* 存储、请求、下载、菜单命令、通知和剪贴板；关闭后脚本仍执行，但不注入 GM_*",
            AppSettings.get(K.SCRIPT_GM_BRIDGE)
        ) { on ->
            AppSettings.set(K.SCRIPT_GM_BRIDGE, on)
            // GM 桥在文档开始前挂载：同样要刷新页面才会真正摘掉/加上。
            RuntimeFlags.reloadPagesOnResume = true
            Nav.toast(if (on) "已开启 GM_* 原生桥，返回页面刷新后生效" else "已关闭 GM_* 原生桥，返回页面刷新后生效")
        }

        AlertDialog.Builder(ctx)
            .setTitle("注入")
            .setView(column)
            .setPositiveButton("完成", null)
            .show()
    }

    /** 脚本依赖：现有缓存计数 + 刷新动作。 */
    private fun showDependencies() {
        val all = OlfactServices.scriptStore?.all().orEmpty().filter { it.enabled }
        val status = (OlfactServices.scripts as? ScriptSourceImpl)?.dependencyStatus(all)
        val detail = when {
            status == null -> "脚本模块未就绪，无法读取依赖状态。"
            status.total == 0 -> "已启用的脚本没有声明 @require / @resource 依赖。"
            else -> "已启用脚本已缓存 ${status.cached}/${status.total} 个依赖（@require / @resource）。\n" +
                "刷新会重新下载这些依赖，下载失败时保留原缓存。"
        }
        Dialogs.confirm(
            requireContext(),
            "脚本依赖",
            detail,
            positiveLabel = "刷新缓存"
        ) { refreshDependencies() }
    }

    /** 脚本菜单命令：点条目执行；「移除命令」恢复旧版长按移除的能力。 */
    private fun showMenuCommands() {
        val commands = ScriptMenuStore.shared.list()
        if (commands.isEmpty()) {
            Nav.toast("还没有脚本菜单命令")
            return
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle("脚本菜单命令")
            .setItems(commands.map { it.caption }.toTypedArray()) { _, index ->
                commands.getOrNull(index)?.let(::runMenuCommand)
            }
            .setNeutralButton("移除命令", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                pickMenuCommandToRemove()
            }
        }
        dialog.show()
    }

    private fun pickMenuCommandToRemove() {
        val commands = ScriptMenuStore.shared.list()
        if (commands.isEmpty()) {
            Nav.toast("还没有脚本菜单命令")
            return
        }
        Dialogs.choose(requireContext(), "移除脚本菜单命令", commands.map { it.caption }, -1) { index ->
            val command = commands.getOrNull(index) ?: return@choose
            if (ScriptMenuStore.shared.unregister(command.id)) {
                Nav.toast("已移除「${command.caption}」")
            } else {
                Nav.toast("命令已不存在")
            }
        }
    }

    private fun showAboutDialog() = showTextDialog("实现说明", ABOUT_TEXT)

    private fun showTextDialog(title: String, text: String) {
        val ctx = requireContext()
        val view = TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_secondary))
            setPadding(ctx.dp(20), ctx.dp(8), ctx.dp(20), ctx.dp(8))
            setLineSpacing(0f, 1.4f)
        }
        val scroll = ScrollView(ctx).apply { addView(view) }
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun exportAll() {
        val all = OlfactServices.scriptStore?.all().orEmpty()
        if (all.isEmpty()) {
            Nav.toast("还没有可导出的脚本")
            return
        }
        shareAll(all)
    }

    // ------------------------------------------------------------------ 导入/导出

    private fun importScript() {
        Dialogs.choose(requireContext(), "导入脚本", listOf("粘贴代码", "从网址导入"), -1) { index ->
            if (index == 0) {
                edit(null)
            } else {
                Dialogs.input(
                    requireContext(),
                    "脚本地址",
                    hint = "https://greasyfork.org/scripts/xxx.user.js"
                ) { url ->
                    if (url.isBlank()) return@input
                    installFromUrl(url.trim())
                }
            }
        }
    }

    private fun installFromUrl(url: String) {
        val source = OlfactServices.scriptStore
        if (source == null) {
            Nav.toast("脚本模块未接入")
            return
        }
        Nav.toast("正在下载…")
        source.installFromUrl(url) { ok, message ->
            Nav.toast(if (ok) "已安装 $message" else "安装失败：$message")
            // 新脚本可能带 @require / @resource：装完立刻排队下载依赖，下一次开页面就能用上。
            if (ok) (OlfactServices.scripts as? ScriptSourceImpl)?.prefetchDependencies()
            render()
        }
    }

    private fun refreshDependencies() {
        val source = OlfactServices.scripts as? ScriptSourceImpl
        if (source == null) {
            Nav.toast("脚本模块未接入，无法刷新依赖")
            return
        }
        val status = try {
            source.refreshDependencies()
        } catch (failure: Exception) {
            Nav.toast("刷新依赖失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        if (status.total == 0) {
            Nav.toast("已启用的脚本没有声明依赖")
            return
        }
        Nav.toast("正在下载依赖：已缓存 ${status.cached}/${status.total}")
        // 下载在后台线程完成：过几秒重绘一次，让状态跟上结果。
        view?.postDelayed({ if (isAdded) render() }, 2500)
    }

    private fun runMenuCommand(command: ScriptMenuStore.Command) {
        val surface = menuSurface()
        ScriptMenuRunner.run(
            command = command,
            currentUrl = { surface?.url() },
            evaluate = { js, callback ->
                val target = surface
                if (target == null) callback("") else target.evaluateJavascript(js, callback)
            },
            onResult = { result ->
                Nav.toast(
                    when (result) {
                        ScriptMenuRunner.Result.STARTED -> "已执行「${command.caption}」"
                        ScriptMenuRunner.Result.NO_PAGE -> "当前没有打开的网页；请先打开脚本注册的页面"
                        ScriptMenuRunner.Result.WRONG_SITE -> {
                            val host = ScriptMenuRunner.hostOf(command.pageUrl).orEmpty()
                            "该命令只在 $host 生效，当前页不是同一站点"
                        }
                        ScriptMenuRunner.Result.CALLBACK_MISSING -> "页面里没有这条命令的回调（可能已换页），刷新页面后重试"
                        ScriptMenuRunner.Result.FAILED -> "命令执行失败"
                    }
                )
            }
        )
    }

    /**
     * 执行脚本菜单用哪个渲染器。
     *
     * 用户是从浏览器主菜单/设置页点进来的：停留在设置页时 `BrowserFragment` 已被替换，
     * `ActiveSurface` 会被清空，但 WebView 还在 `SurfaceCache` 里。这里取缓存的当前标签
     * 页面执行命令，并立刻放回缓存（同一个实例，不重建 WebView）。
     */
    private fun menuSurface(): BrowserSurface? {
        ActiveSurface.current?.let { return it }
        val tabId = BrowserSession.current()?.id ?: return null
        val cached = SurfaceCache.take(tabId) ?: return null
        SurfaceCache.offer(tabId, cached)
        return cached.takeIf { it.view() != null }
    }

    // ------------------------------------------------------------------ 编辑/导出

    private fun readCode(script: UserScript): String? {
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，无法读取正文")
            return null
        }
        return try {
            store.code(script.id)
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败：${failure.localizedMessage ?: "存储错误"}")
            null
        }
    }

    private fun edit(script: UserScript?) {
        val ctx = Nav.context() ?: return
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，暂不能保存")
            return
        }
        val initialCode = if (script == null) DEFAULT_CODE else try {
            store.code(script.id) ?: run {
                Nav.toast("脚本正文不存在，无法编辑")
                return
            }
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        val editor = EditText(ctx).apply {
            setText(initialCode)
            hint = "// ==UserScript=="
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
            maxLines = 14
            gravity = Gravity.TOP or Gravity.START
            setHorizontallyScrolling(false)
            isVerticalScrollBarEnabled = true
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(if (script == null) "新建脚本" else "编辑：${script.name}")
            .setView(editor)
            .setPositiveButton("保存", null)
            .setNeutralButton("导出", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            val neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            neutral.isEnabled = script != null
            neutral.setOnClickListener {
                val current = script ?: return@setOnClickListener
                shareOne(current, editor.text.toString())
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = editor.text.toString()
                if (code.isBlank()) {
                    Nav.toast("脚本内容不能为空")
                    return@setOnClickListener
                }
                val activeStore = OlfactServices.scriptStore
                if (activeStore == null) {
                    Nav.toast("脚本模块未就绪，输入仍保留，请稍后重试")
                    return@setOnClickListener
                }
                val target = script ?: UserScript(
                    id = UUID.randomUUID().toString(),
                    name = "未命名脚本",
                    matches = listOf("*://*/*")
                )
                try {
                    activeStore.save(target.copy(code = code))
                } catch (failure: Exception) {
                    Nav.toast("保存失败：${failure.localizedMessage ?: "存储错误"}；输入仍保留")
                    editor.requestFocus()
                    return@setOnClickListener
                }
                AppLog.i("script", "保存脚本 ${target.name}")
                dialog.dismiss()
                // @grant 只记录不限制：保存后把高风险声明提示给用户，并在日志里留痕（ScriptStore 已记）。
                val saved = activeStore.all().firstOrNull { it.id == target.id }
                val invalid = saved?.matches.orEmpty().count { !UrlPatterns.isValidMatchPattern(it) }
                Nav.toast(if (invalid > 0) "已保存，$invalid 条 @match 无效，不会命中" else "已保存")
                val grantWarnings = saved?.grants?.let { ScriptPermissions.warnings(it) }.orEmpty()
                if (grantWarnings.isNotEmpty()) Nav.toast(grantWarnings.first())
                (OlfactServices.scripts as? ScriptSourceImpl)?.prefetchDependencies()
                render()
            }
        }
        dialog.show()
        ImeInput.open(dialog, editor)
    }

    private fun showDeletedScriptUndo(script: UserScript, body: String) {
        val root = view ?: return
        com.google.android.material.snackbar.Snackbar
            .make(root, "GM 值无法恢复，已删除「${script.name}」", com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction("撤销") { restoreDeletedScript(script, body) }
            .show()
    }

    private fun restoreDeletedScript(script: UserScript, body: String) {
        val activeStore = OlfactServices.scriptStore
        if (activeStore == null) {
            showUndoRetry(script, body, "脚本模块未就绪，撤销未完成")
            return
        }
        try {
            activeStore.restore(script.copy(code = body))
            if (activeStore.all().none { it.id == script.id }) {
                showUndoRetry(script, body, "撤销未完成")
                return
            }
        } catch (failure: Exception) {
            showUndoRetry(script, body, "撤销失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        render()
        Nav.toast("已恢复「${script.name}」")
    }

    private fun showUndoRetry(script: UserScript, body: String, message: String) {
        Nav.toast("$message；正文仍保留，可重试")
        val root = view ?: return
        com.google.android.material.snackbar.Snackbar
            .make(root, message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction("重试") { restoreDeletedScript(script, body) }
            .show()
    }

    private fun shareAll(scripts: List<UserScript>) {
        val store = OlfactServices.scriptStore ?: return
        val entries = ArrayList<ScriptBundle.Entry>(scripts.size)
        scripts.forEach { script ->
            val code = runCatching { store.code(script.id) }.getOrNull() ?: return@forEach
            entries.add(ScriptBundle.Entry(script, code))
        }
        shareText(ScriptBundle.export(entries), ScriptBundle.fileName())
    }

    private fun exportScript(script: UserScript) {
        val code = readCode(script) ?: return
        if (code.isBlank()) {
            // 原版分享前先判空：「插件内容为空！」
            Nav.toast("插件内容为空！")
            return
        }
        shareText(ScriptBundle.export(listOf(ScriptBundle.Entry(script, code))), scriptFileName(script))
    }

    private fun shareOne(script: UserScript, code: String) {
        if (code.isBlank()) {
            Nav.toast("插件内容为空！")
            return
        }
        shareText(ScriptBundle.export(listOf(ScriptBundle.Entry(script, code))), scriptFileName(script))
    }

    /**
     * 原版「外部打开」：`ShareUtil.findChooserToDeal(context, "file://" + .js 路径)`。
     * 这里把脚本正文写成缓存里的 `.user.js`，再交给系统「用其它应用打开」。
     */
    private fun openExternal(script: UserScript) {
        val ctx = Nav.context() ?: return
        val code = readCode(script) ?: return
        if (code.isBlank()) {
            Nav.toast("插件内容为空！")
            return
        }
        val file = writeCacheFile(scriptFileName(script), code) ?: return
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/javascript")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(intent, "外部打开"))
        } catch (_: Exception) {
            Nav.toast("没有能打开 .js 文件的应用")
        }
    }

    /** 写缓存目录再走 FileProvider 分享：不需要 SAF 权限，也不改动 manifest。 */
    private fun shareText(text: String, fileName: String) {
        val ctx = Nav.context() ?: return
        val file = writeCacheFile(fileName, text) ?: return
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/javascript"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(send, "导出脚本"))
        } catch (failure: Exception) {
            Nav.toast("导出失败：${failure.localizedMessage ?: "无法分享文件"}")
        }
    }

    private fun writeCacheFile(fileName: String, text: String): File? {
        val ctx = Nav.context() ?: return null
        return try {
            val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, fileName)
            file.writeText(text, Charsets.UTF_8)
            file
        } catch (failure: Exception) {
            Nav.toast("导出失败：${failure.localizedMessage ?: "无法写文件"}")
            null
        }
    }

    private fun scriptFileName(script: UserScript): String =
        script.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").ifBlank { "script" } + ".user.js"

    override fun onDestroyView() {
        adapter = null
        addAction = null
        super.onDestroyView()
    }

    // ------------------------------------------------------------------ 排序拖拽

    /**
     * 复刻原版 `JSListActivity$4`（`ItemTouchHelper.Callback`）：
     * - `isLongPressDragEnabled()` = 排序模式；
     * - `getMovementFlags`：GridLayoutManager → `makeMovementFlags(15, 0)`（上下左右），
     *   LinearLayoutManager → `makeMovementFlags(3, 0)`，其它 0；
     * - `onMove`：交换 `rules` 并 `notifyItemMoved`；
     * - `clearView`：`notifyDataSetChanged`；
     * - `onSelectedChanged`：非 IDLE 时震动 70ms（异常吞掉）。
     */
    private inner class ScriptSortCallback : ItemTouchHelper.Callback() {

        override fun isLongPressDragEnabled(): Boolean = sorting

        override fun getMovementFlags(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder
        ): Int {
            val flags = when (recyclerView.layoutManager) {
                is GridLayoutManager -> 15
                is LinearLayoutManager -> 3
                else -> 0
            }
            return makeMovementFlags(flags, 0)
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.adapterPosition
            val to = target.adapterPosition
            if (from < 0 || to < 0 || from == to) return false
            val a = adapter ?: return false
            val moving = a.items().getOrNull(from) ?: return false
            val targetScript = a.items().getOrNull(to) ?: return false
            a.move(from, to)
            if (sorting) {
                // adapter 可能是搜索过滤后的子集，不能直接用 from/to 改完整草稿；
                // 按被移动项与目标项 id 调整完整草稿，过滤/清空搜索后顺序仍然正确。
                val draftFrom = sortDraftIds.indexOf(moving.id)
                if (draftFrom >= 0) {
                    sortDraftIds.removeAt(draftFrom)
                    val draftTarget = sortDraftIds.indexOf(targetScript.id)
                    if (draftTarget >= 0) {
                        val insertAt = (if (from < to) draftTarget + 1 else draftTarget)
                            .coerceIn(0, sortDraftIds.size)
                        sortDraftIds.add(insertAt, moving.id)
                    } else {
                        sortDraftIds.add(draftFrom.coerceAtMost(sortDraftIds.size), moving.id)
                    }
                }
            }
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            adapter?.notifyDataSetChanged()
        }

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            if (actionState != ItemTouchHelper.ACTION_STATE_IDLE) {
                // 与系统列表一致的长按触感；不需要新增 VIBRATE 权限，也遵循用户的系统触感设置。
                view?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
            super.onSelectedChanged(viewHolder, actionState)
        }
    }

    companion object {
        private const val ADD_LABEL = "新增"
        private const val SAVE_SORT_LABEL = "保存排序"
        private const val KEY_QUERY = "script.query"
        private const val KEY_SORTING = "script.sorting"
        private const val KEY_SORT_DRAFT = "script.sort_draft"

        /** 原版 confirm 正文；`hiker://` 举例那句属于原版规则引擎，olfact 没有，已裁掉。 */
        private const val SORT_CONFIRM_TEXT =
            "确定后长按插件名即可拖拽排序，此排序结果仅作为显示使用，不会作为网页里面加载顺序的依据，" +
                "插件之间不要通过加载顺序来相互依赖，可以分模块后按需加载。"

        private const val EXIT_SORT_TEXT =
            "排序结果还没有保存哦，建议先点击右上角保存按钮来保存排序结果再退出当前页面，" +
                "当然也可以选择不保存，确定不保存强制退出该页面？"

        private const val DEFAULT_CODE =
            "// 匹配：*://*/*\n(function () {\n  console.log('hello from olfact userscript');\n})();"

        private const val ABOUT_TEXT =
            "脚本通过 addDocumentStartJavaScript 注入页面，注入时机由 @run-at 决定" +
                "（document-body 按 document-end 处理）；@noframes 只允许顶层文档执行。" +
                "\n\n@require 依赖按声明顺序下载缓存后拼在脚本体之前，@resource 供 " +
                "GM_getResourceText / GM_getResourceURL 读取，缺失时跳过并记日志、不阻塞页面。" +
                "\n\n@grant 只做记录与提示，不逐项限权（GM_* 是整页可用的原生桥，不做严格沙箱）；" +
                "@connect 也不限制请求目标，只应安装可信脚本。@grant none 的脚本不声明 GM API。" +
                "\n\n检查更新：按脚本头的 @updateURL（优先）或 @downloadURL 下载，按版本号数值比较，" +
                "有新版才安装并保留原启用状态；安装后请刷新页面。@include/@exclude 支持 /正则/flags。" +
                "\n\nGM_xmlhttpRequest 支持 onprogress/onloadstart/onloadend/onabort/onerror/ontimeout、" +
                "abort() 取消以及 arraybuffer/blob 二进制响应；GM_openInTab 在 http/https 下打开新标签页。"
    }
}

/**
 * 两列网格条目：逐层复刻原版 `item_js_rect_radius` 的挂载关系。
 *
 * ```
 * RelativeLayout                       (item 根，match×wrap)
 * └ CardView margin 5dp / minHeight 50dp / 8dp 圆角 / elevation 0   (卡底恒为白色)
 *   └ LinearLayout(btn_bg) padding 5dp / match×wrap                (点击、长按都挂这里)
 *     ├ TextView 标题 16sp #FF222222 单行尾部省略
 *     └ TextView 第二行 12sp #FF222222 单行尾部省略 marginTop 3dp
 * ```
 *
 * 启停只切 `btn_bg` 背景（原版 `JSListAdapter.onBindViewHolder`）：
 * 启用 = `ripple_white`（白底 + `#FFDFDFDF` 波纹），停用 = `ripple_disabled_grey`（`#FFDFDFDF` 底）。
 */
private class ScriptCardAdapter(
    private val onOpen: (UserScript) -> Unit,
    private val onLongPress: (UserScript) -> Unit,
    private val onToggle: (UserScript, Boolean) -> Unit
) : RecyclerView.Adapter<ScriptCardAdapter.Holder>() {

    private val items = mutableListOf<UserScript>()

    fun submit(scripts: List<UserScript>) {
        items.clear()
        items.addAll(scripts)
        notifyDataSetChanged()
    }

    /** 当前显示顺序（保存排序 / 拖拽用）。 */
    fun items(): List<UserScript> = items

    /** 原版 `onMove`：交换列表项并 `notifyItemMoved`；整卡内容由后续 bind 还原。 */
    fun move(from: Int, to: Int) {
        if (from == to) return
        if (from !in items.indices || to !in items.indices) return
        val item = items.removeAt(from)
        items.add(to, item)
        notifyItemMoved(from, to)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val root = RelativeLayout(ctx).apply {
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            )
        }
        val card = CardView(ctx).apply {
            radius = ctx.dp(8).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(
                NightPalette.pick(ctx, Color.WHITE, ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_card))
            )
            clipToOutline = true
            minimumHeight = ctx.dp(50)
        }
        val btnBg = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
        }
        val title = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(
                NightPalette.pick(
                    ctx,
                    Color.parseColor("#FF222222"),
                    ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_sheet_title)
                )
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val desc = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(
                NightPalette.pick(
                    ctx,
                    Color.parseColor("#FF222222"),
                    ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_text_secondary)
                )
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        btnBg.addView(
            title,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        btnBg.addView(
            desc,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dp(3) }
        )
        // 右侧加一个开关：卡片底色只能区分「启用/停用」，而且启停藏在长按菜单第 5 项，
        // 用户要临时关一个脚本得像翻目录（UI 复核）。
        val toggle = cn.olfact.core.uikit.UiSwitch(ctx).apply { isFocusable = true }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(btnBg, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)).apply {
                marginEnd = ctx.dp(6)
            })
        }
        card.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            card,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5)) }
        )
        return Holder(root, btnBg, title, desc, toggle)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val script = items[position]
        holder.bind(script)
    }

    inner class Holder(
        root: View,
        private val btnBg: LinearLayout,
        private val title: TextView,
        private val desc: TextView,
        private val toggle: cn.olfact.core.uikit.UiSwitch
    ) : RecyclerView.ViewHolder(root) {

        private val enabledBg: Drawable = cardSurface(btnBg.context, enabled = true)
        private val disabledBg: Drawable = cardSurface(btnBg.context, enabled = false)

        fun bind(script: UserScript) {
            title.text = entryTitle(script)
            desc.text = entrySubtitle(script)
            btnBg.background = if (script.enabled) enabledBg else disabledBg
            // 停用的脚本标题降透明度：一眼能看出哪个在跑。
            title.alpha = if (script.enabled) 1f else 0.55f
            desc.alpha = if (script.enabled) 1f else 0.55f
            toggle.onCheckedChange = null
            toggle.setChecked(script.enabled, animate = false)
            toggle.onCheckedChange = { checked -> onToggle(script, checked) }
            btnBg.setOnClickListener { onOpen(script) }
            btnBg.setOnLongClickListener {
                onLongPress(script)
                true
            }
        }
    }
}

/**
 * 条目标题：原版 `name` 是 `域名_插件名`，标题取「首个 `_` 之后」。
 * olfact 的 `name` 就是脚本名，因此只在「下划线前的部分确实是本脚本的域名」时按原版规则拆，
 * 避免把 `youtube_adblock` 这种正常名字拆坏。
 */
private fun entryTitle(script: UserScript): String {
    val parts = script.name.split("_")
    if (parts.size > 1 && scriptDomains(script).any { it.equals(parts[0], ignoreCase = true) }) {
        return parts.drop(1).joinToString("_").ifBlank { script.name }
    }
    return script.name
}

/**
 * 条目第二行：原版取 `name` 的首段，等于 `global` 时显示「全局插件（global）」。
 * olfact 的域名在 `@match` 里，取第一个能解析出的域名；没有域名（全站通配）走同一句「全局插件（global）」。
 */
private fun entrySubtitle(script: UserScript): String {
    val parts = script.name.split("_")
    if (parts.size > 1 && scriptDomains(script).any { it.equals(parts[0], ignoreCase = true) }) {
        return parts[0]
    }
    return scriptDomains(script).firstOrNull() ?: GLOBAL_LABEL
}

/** 原版 `JSListAdapter.onBindViewHolder`：`parts[0].equals("global")` 时显示的固定文案。 */
private const val GLOBAL_LABEL = "全局插件（global）"

private fun scriptDomains(script: UserScript): List<String> =
    (script.matches + script.includes)
        .flatMap { ScriptLibraryFilter.domainsOf(it) }
        .filter { it.isNotBlank() }

private fun runAtLabel(script: UserScript): String {
    val raw = script.runAt.ifBlank {
        if (script.runAtStart) "document-start" else "document-end"
    }
    return if (raw.equals("document-body", ignoreCase = true)) {
        "document-body（按 document-end 执行）"
    } else {
        raw
    }
}

/**
 * 把正文 UserScript 头内的 `@name` 同步为新名称；没有 plain `@name` 时补一行。
 * 无 `==UserScript==` 头的裸脚本原样返回（名称只存在仓库元数据里）。
 */
private fun withUserScriptName(code: String, newName: String): String {
    val marker = "==UserScript=="
    val start = code.indexOf(marker)
    if (start < 0) return code
    val from = start + marker.length
    val closing = code.indexOf("==/UserScript==", from)
    val to = if (closing < 0) code.length else closing
    val block = code.substring(from, to)
    var replaced = false
    val lines = block.split("\n").map { rawLine ->
        val carriage = if (rawLine.endsWith("\r")) "\r" else ""
        val line = rawLine.removeSuffix("\r")
        val meta = line.trim().removePrefix("//").removePrefix("*").trim()
        if (!meta.startsWith("@")) return@map rawLine
        val space = meta.indexOf(' ')
        val key = if (space < 0) meta.substring(1) else meta.substring(1, space)
        if (!key.equals("name", ignoreCase = true)) return@map rawLine
        val at = line.indexOf('@')
        if (at < 0) return@map rawLine
        val keyEnd = at + 1 + key.length
        val rest = line.substring(keyEnd)
        val gap = rest.takeWhile { it == ' ' || it == '\t' }.let { if (it.isEmpty()) " " else it }
        replaced = true
        line.substring(0, keyEnd) + gap + newName + carriage
    }.joinToString("\n")
    val updatedBlock = if (replaced) {
        lines
    } else {
        val newline = if (code.contains("\r\n")) "\r\n" else "\n"
        newline + "// @name         " + newName + block
    }
    return code.substring(0, from) + updatedBlock + code.substring(to)
}

/** 条目卡底色：启用 = 白底 + #DFDFDF 波纹；停用 = #DFDFDF 底（原版 ripple_white / ripple_disabled_grey）。夜间用深色卡片/选中底。 */
private fun cardSurface(ctx: Context, enabled: Boolean): Drawable {
    val night = NightPalette.isNight(ctx)
    val color = when {
        enabled && night -> ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_card)
        enabled -> Color.WHITE
        night -> ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_card_pressed)
        else -> Color.parseColor("#FFDFDFDF")
    }
    val base = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(8).toFloat()
        setColor(color)
    }
    val mask = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(8).toFloat()
        setColor(Color.WHITE)
    }
    return RippleDrawable(
        ColorStateList.valueOf(
            if (night) Color.parseColor("#33FFFFFF") else Color.parseColor("#FFDFDFDF")
        ),
        base,
        mask
    )
}

private fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
