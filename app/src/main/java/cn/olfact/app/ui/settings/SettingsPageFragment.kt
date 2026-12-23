package cn.olfact.app.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.activity.result.contract.ActivityResultContracts
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.databinding.FragmentSettingsPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.SettingItem
import cn.olfact.web.browser.UaManager

/**
 * 通用设置页渲染器：拿着 [Spec] 画白卡片分组。
 *
 * 好处是 13 个设置子页只有数据、没有各自的一份布局；
 * 视觉与交互（开关/单选/输入/跳转）只维护一处。
 * 视觉对齐 docs/refs/18-设置-基本设置.jpg：白卡片 10dp 圆角、卡片间距 16dp、
 * 行高 56dp、无组内分隔线、段落标题 13sp 灰、footer 12sp 更浅。
 */
class SettingsPageFragment : Fragment(R.layout.fragment_settings_page) {

    private var binding: FragmentSettingsPageBinding? = null

    /** 首次 onResume 紧跟 onViewCreated，不需要重复渲染。 */
    private var renderedOnce = false

    /** 需要系统选择器的行：选完文件/目录后再跑原来的动作。 */
    private var pendingTreeAction: (() -> Unit)? = null

    /**
     * 从设置搜索进来的定位词：通常是行标题；只命中入口关键词时是关键词本身，
     * 渲染完成后按「标题 → 标题/摘要包含」依次找行再滚动（审计 APP-P2-07）。
     */
    private var pendingHighlight: String? = null

    /** 标题 → 行 View：搜索定位要按标题找到那一行，从子页返回时要按它就地刷新。 */
    private var rowViews: MutableMap<String, SettingItem> = mutableMapOf()

    /**
     * 返回栈监听：`Nav.push` 是 add 叠层，弹回下层不会触发 `onResume`，
     * 所以「从子页返回后重算行状态」必须挂在这里（否则 summaryProvider 行、勾选态一直是旧快照）。
     */
    private val backStackWatcher = FragmentManager.OnBackStackChangedListener {
        if (binding != null && parentFragmentManager.findFragmentById(id) === this) refreshRowStates()
    }

    /**
     * 网页定位：开启「允许网页获取位置」时申请系统运行时权限。
     *
     * WebView 的 `GeolocationPermissions` 只表达页面级许可，真正取坐标还要求宿主 App
     * 持有 ACCESS_FINE/COARSE_LOCATION；没有这一步时开关看似打开、页面实际拿不到位置。
     */
    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            Nav.toast("已授权网页定位")
        } else {
            AppSettings.set(K.ALLOW_LOCATION, false)
            Nav.toast("未授予定位权限，已关闭「允许网页获取位置」")
            if (isAdded) renderSpec(SettingsSpecs.build(pageId))
        }
    }

    /**
     * WebRTC 采集权限：只有在用户显式打开「允许 WebRTC」时才申请摄像头/麦克风。
     *
     * 默认关闭 WebRTC 时页面接口已被移除，不需要、也不应该提前要权限；
     * 用户拒绝授权时保持开关开启（仍可建立数据连接），只提示无法采集音视频。
     */
    private val mediaPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val camera = result[Manifest.permission.CAMERA] == true
        val audio = result[Manifest.permission.RECORD_AUDIO] == true
        when {
            camera && audio -> Nav.toast("已授予摄像头与麦克风权限")
            camera -> Nav.toast("已授予摄像头权限；未授予麦克风权限，网页无法采集音频")
            audio -> Nav.toast("已授予麦克风权限；未授予摄像头权限，网页无法采集视频")
            else -> Nav.toast("未授予摄像头/麦克风权限：网页仍可建立 WebRTC 数据连接，但不能采集音视频")
        }
    }

    /**
     * 「转存公开目录」的 SAF 目录授权。
     *
     * 授权必须由用户点系统选择器给出，所以只能挂在 Fragment 的 result API 上；
     * 拿到的 URI 要立刻 takePersistableUriPermission，否则重启后读不了（下载模块靠它复制文件）。
     */
    private val treePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val action = pendingTreeAction
        pendingTreeAction = null
        val ctx = context ?: return@registerForActivityResult
        if (uri == null) {
            Nav.toast("没有选择目录")
            return@registerForActivityResult
        }
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        AppSettings.set(K.DL_TRANSFER_TREE_URI, uri.toString())
        action?.invoke()
        if (isAdded) renderSpec(SettingsSpecs.build(pageId))
    }

    /** 当前设置子页 id（basic / appearance / …），用于导航 toggle 匹配。 */
    val pageId: String
        get() = requireArguments().getString(ARG_ID).orEmpty()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentSettingsPageBinding.bind(view)
        binding = b

        val id = requireArguments().getString(ARG_ID).orEmpty()
        pendingHighlight = requireArguments().getString(ARG_HIGHLIGHT)?.takeIf { it.isNotBlank() }
        val spec = SettingsSpecs.build(id)
        b.header.title = spec.title
        b.header.onBack = { Nav.pop() }
        renderSpec(spec)
        parentFragmentManager.addOnBackStackChangedListener(backStackWatcher)
    }

    /**
     * 从系统选择器 / 权限弹窗返回时重画一次：`Row.Value`（自定义 UA、搜索模板…）是构建时读的快照。
     *
     * 从设置子页返回不走这里（add 叠层下层不暂停，见 [backStackWatcher]），
     * 那条路径由 [refreshRowStates] 就地刷新，不整页重建。
     */
    override fun onResume() {
        super.onResume()
        val b = binding ?: return
        if (!renderedOnce) {
            renderedOnce = true
            return
        }
        val id = requireArguments().getString(ARG_ID).orEmpty()
        val spec = SettingsSpecs.build(id)
        b.header.title = spec.title
        renderSpec(spec)
    }

    private fun renderSpec(spec: Spec) {
        val b = binding ?: return
        b.sections.removeAllViews()
        rowViews = mutableMapOf()
        var first = true
        spec.sections.forEach { section ->
            section.title?.let { b.sections.addView(sectionLabel(it)) }
            if (section.rows.isNotEmpty()) {
                val group = SettingGroup(requireContext())
                section.rows.forEach { row ->
                    val view = buildRow(row)
                    rowViews[titleOf(row)] = view
                    group.addRow(view)
                }
                b.sections.addView(group, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = resources.getDimensionPixelSize(
                        if (first) R.dimen.settings_first_card_gap else R.dimen.settings_card_gap
                    )
                })
                first = false
            }
            section.footer?.let { b.sections.addView(footerLabel(it)) }
        }
        spec.footer?.let { b.sections.addView(footerLabel(it)) }
        scrollToHighlight(b, spec)
    }

    /**
     * 重新成为栈顶时，只按最新设置就地刷新已建行的值 / 副标题 / 勾选态。
     *
     * 不整页 `removeAllViews`：整页重建会丢滚动位置、并闪一下；
     * 行标题不会变，所以按标题就能找回原来那一行。
     */
    private fun refreshRowStates() {
        for (section in SettingsSpecs.build(pageId).sections) {
            for (row in section.rows) {
                val item = rowViews[titleOf(row)] ?: continue
                when (row) {
                    is Row.Toggle -> item.isCheckedItem = AppSettings.get(row.key)
                    is Row.Choice -> item.value =
                        row.options.firstOrNull { it.first == AppSettings.get(row.key) }?.second ?: "未设置"
                    is Row.IntChoice -> item.value =
                        row.options.firstOrNull { it.first == AppSettings.get(row.key) }?.second ?: "未设置"
                    is Row.LongChoice -> item.value =
                        row.options.firstOrNull { it.first == AppSettings.get(row.key) }?.second ?: "未设置"
                    is Row.Value -> item.value = row.value()
                    is Row.TextInput -> item.value = row.value().ifBlank { "未设置" }
                    // Action 的 summary 也取自构建时的设置快照（如「选择转存目录」），一并刷新。
                    is Row.Action -> item.summary = row.summary
                    is Row.Nav -> item.summary = summaryOf(row)
                }
            }
        }
    }

    /** 行标题：搜索命中时按它定位（[Row] 各分支都有 title）。 */
    private fun titleOf(row: Row): String = when (row) {
        is Row.Toggle -> row.title
        is Row.Choice -> row.title
        is Row.IntChoice -> row.title
        is Row.LongChoice -> row.title
        is Row.Value -> row.title
        is Row.TextInput -> row.title
        is Row.Action -> row.title
        is Row.Nav -> row.title
    }

    /** 行副标题（Nav 行取 summaryProvider 的当前值），搜索降级定位要拿它做包含匹配。 */
    private fun summaryOf(row: Row): String? = when (row) {
        is Row.Toggle -> row.summary
        is Row.Choice -> row.summary
        is Row.IntChoice -> row.summary
        is Row.LongChoice -> row.summary
        is Row.Value -> row.summary
        is Row.TextInput -> row.summary
        is Row.Action -> row.summary
        is Row.Nav -> row.summaryProvider?.invoke() ?: row.summary
    }

    /**
     * 设置搜索的「包含：xxx」跳转：滚到命中行并做一次淡出高亮。
     *
     * 只做一次（[pendingHighlight] 用完即清），`onResume` 重画时不会再跳回去；
     * 行 View 尚未布局时用 `post` 等一帧再取 `top`。
     */
    private fun scrollToHighlight(b: FragmentSettingsPageBinding, spec: Spec) {
        val target = pendingHighlight ?: return
        val view = findHighlightRow(spec, target) ?: run {
            // 入口关键词在该页找不到任何标题 / 摘要包含它的行：保持当前滚动位置（不硬跳）。
            pendingHighlight = null
            return
        }
        pendingHighlight = null
        val scroll = b.settingsScroll
        scroll.post {
            if (binding !== b || !view.isAttachedToWindow) return@post
            val y = (view.top + containerTopInSections(b, view)).coerceAtLeast(0)
            scroll.smoothScrollTo(0, (y - dp(24)).coerceAtLeast(0))
            flashRow(view)
        }
    }

    /**
     * 搜索定位：先按标题精确匹配（入口命中子页行标题时传进来的就是标题）；
     * 只命中入口关键词时（如搜「夜间 / 护眼 / 画中画 / 倍速」）退化为
     * 「标题包含 → 摘要包含」的首个命中行，避免点进子页后停在本页顶部。
     */
    private fun findHighlightRow(spec: Spec, keyword: String): View? {
        rowViews[keyword]?.let { return it }
        val rows = spec.sections.asSequence().flatMap { it.rows.asSequence() }
        // 标题命中比摘要命中更精确（摘要里可能顺带提到别的关键词），所以分两轮找。
        val row = rows.firstOrNull { titleOf(it).contains(keyword, ignoreCase = true) }
            ?: rows.firstOrNull { summaryOf(it)?.contains(keyword, ignoreCase = true) == true }
            ?: return null
        return rowViews[titleOf(row)]
    }

    /** 行的 `top` 是相对其所在 `SettingGroup` 的，累加中间容器到 `sections` 的偏移。 */
    private fun containerTopInSections(b: FragmentSettingsPageBinding, view: View): Int {
        var offset = 0
        var parent: View? = view.parent as? View
        while (parent != null && parent !== b.sections) {
            offset += parent.top
            parent = parent.parent as? View
        }
        return offset
    }

    /** 淡出高亮：柔和主题色盖在行上 900ms 后移除，不改行本身的背景。 */
    private fun flashRow(view: View) {
        val drawable = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(requireContext().accentSoftColor())
            alpha = 0xFF
        }
        view.foreground = drawable
        android.animation.ValueAnimator.ofInt(0xFF, 0x00).apply {
            duration = 900L
            addUpdateListener { drawable.alpha = it.animatedValue as Int }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (view.foreground === drawable) view.foreground = null
                }
            })
            start()
        }
    }

    private fun sectionLabel(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_text_secondary))
        setPadding(dp(4), dp(20), dp(4), dp(8))
    }

    private fun footerLabel(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_text_hint))
        setPadding(dp(4), dp(8), dp(4), dp(4))
        setLineSpacing(0f, 1.4f)
    }

    private fun buildRow(row: Row): SettingItem = when (row) {
        is Row.Toggle -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            // 原版设置子页的布尔项是 16dp 勾选框（紫色选中态），不是开关。
            mode = SettingItem.Mode.CHECKBOX
            isCheckedItem = AppSettings.get(row.key)
            onCheckedChange = {
                AppSettings.set(row.key, it)
                onSettingChanged(row.key.name, it)
            }
        }

        is Row.Choice -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            mode = SettingItem.Mode.CHEVRON
            value = row.options.firstOrNull { it.first == AppSettings.get(row.key) }?.second ?: "未设置"
            onClickAction = {
                val current = AppSettings.get(row.key)
                val index = row.options.indexOfFirst { it.first == current }
                Dialogs.choose(requireContext(), row.title, row.options.map { it.second }, index) { picked ->
                    val pickedValue = row.options[picked].first
                    AppSettings.set(row.key, pickedValue)
                    if (!onSettingChanged(row.key.name, pickedValue)) {
                        // 只更新这一行的值，不再整页 removeAllViews。
                        value = row.options.firstOrNull { it.first == pickedValue }?.second ?: "未设置"
                    }
                }
            }
        }

        is Row.IntChoice -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            mode = SettingItem.Mode.CHEVRON
            value = row.options.firstOrNull { it.first == AppSettings.get(row.key) }?.second ?: "未设置"
            onClickAction = {
                val current = AppSettings.get(row.key)
                val index = row.options.indexOfFirst { it.first == current }
                Dialogs.choose(requireContext(), row.title, row.options.map { it.second }, index) { picked ->
                    val pickedValue = row.options[picked].first
                    AppSettings.set(row.key, pickedValue)
                    if (!onSettingChanged(row.key.name, pickedValue)) {
                        // 只更新这一行的值，不再整页 removeAllViews。
                        value = row.options.firstOrNull { it.first == pickedValue }?.second ?: "未设置"
                    }
                }
            }
        }

        is Row.LongChoice -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            mode = SettingItem.Mode.CHEVRON
            value = row.options.firstOrNull { it.first == AppSettings.get(row.key) }?.second ?: "未设置"
            onClickAction = {
                val current = AppSettings.get(row.key)
                val index = row.options.indexOfFirst { it.first == current }
                Dialogs.choose(requireContext(), row.title, row.options.map { it.second }, index) { picked ->
                    val pickedValue = row.options[picked].first
                    AppSettings.set(row.key, pickedValue)
                    if (!onSettingChanged(row.key.name, pickedValue)) {
                        // 只更新这一行的值，不再整页 removeAllViews。
                        value = row.options.firstOrNull { it.first == pickedValue }?.second ?: "未设置"
                    }
                }
            }
        }

        is Row.Value -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            mode = if (row.onClick != null) SettingItem.Mode.CHEVRON else SettingItem.Mode.NONE
            value = row.value()
            onClickAction = row.onClick
        }

        is Row.TextInput -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            mode = SettingItem.Mode.CHEVRON
            value = row.value().ifBlank { "未设置" }
            onClickAction = { editTextSetting(row, this) }
        }

        is Row.Action -> SettingItem(requireContext()).apply {
            title = row.title
            summary = row.summary
            // 破坏性动作（清除数据 / 恢复默认）用危险色标题，和普通跳转区分开。
            if (row.danger) setTitleColor(R.color.danger)
            // 原版可执行的行（清除数据、检查更新…）右侧都有箭头。
            mode = SettingItem.Mode.CHEVRON
            onClickAction = {
                if (row.pickTree) {
                    pendingTreeAction = row.onClick
                    runCatching { treePicker.launch(null) }
                        .onFailure { Nav.toast("打不开系统目录选择器") }
                } else {
                    row.onClick()
                }
            }
        }

        is Row.Nav -> SettingItem(requireContext()).apply {
            title = row.title
            summary = summaryOf(row)
            mode = SettingItem.Mode.CHEVRON
            onClickAction = { Nav.push(row.target()) }
        }
    }

    private fun editTextSetting(row: Row.TextInput, item: SettingItem) {
        Dialogs.inputValidated(
            context = requireContext(),
            title = row.title,
            initial = row.value(),
            hint = row.hint,
            validate = { raw -> row.validate(raw.trim()) },
            onConfirm = { raw ->
                val text = raw.trim()
                row.onSave(text)
                // 只更新这一行的显示值，不整页重建：保存后滚动位置不跳、也不会闪一下整页。
                item.value = row.value().ifBlank { "未设置" }
                Nav.toast("已更新${row.title}")
            }
        )
    }

    /**
     * 申请 WebRTC 所需的系统采集权限（已授予的不重复申请）。
     *
     * 这里用 `runCatching` 包住 launcher：Activity 尚未恢复/重建中的极端时机调用
     * 只会得到一次提示，而不是让设置页崩溃。
     */
    private fun requestMediaPermissions() {
        val ctx = context ?: return
        val camera = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val audio = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (camera && audio) return
        val missing = buildList {
            if (!camera) add(Manifest.permission.CAMERA)
            if (!audio) add(Manifest.permission.RECORD_AUDIO)
        }
        runCatching { mediaPermission.launch(missing.toTypedArray()) }
            .onFailure { Nav.toast("无法申请摄像头/麦克风权限，请在系统设置里手动授予") }
    }

    /**
     * 设置项改变后的即时生效逻辑。
     * @return true 表示已经触发 Activity 重建，调用方不要再 refresh 旧 View。
     */
    private fun onSettingChanged(key: String, value: Any?): Boolean {
        when (key) {
            K.NIGHT_MODE.name -> {
                val mode = when (value as? Int) {
                    1 -> AppCompatDelegate.MODE_NIGHT_YES
                    2 -> AppCompatDelegate.MODE_NIGHT_NO
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
                // 跟随系统切到相同明暗时不会重建，仍需调用方更新行值。
                AppCompatDelegate.setDefaultNightMode(mode)
            }

            K.FONT_SCALE.name -> {
                requireActivity().recreate()
                return true
            }

            K.BOTTOM_STYLE.name -> {
                (requireActivity() as? MainActivity)?.applyBottomBarStyle()
            }

            K.EYE_CARE.name -> {
                (requireActivity() as? MainActivity)?.applyEyeCare()
            }

            K.HISTORY_LIMIT.name -> {
                HistoryStore.trim(requireContext())
            }

            K.PRIVACY_CLEAR_ON_EXIT.name -> {
                if (value == true) Nav.toast("开启后，退出应用会清除历史、缓存、Cookie、本地存储、标签会话与最近嗅探：所有网站都会退出登录")
            }

            K.ALLOW_LOCATION.name -> {
                if (value == true) {
                    val ctx = requireContext()
                    val fine = ContextCompat.checkSelfPermission(
                        ctx,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    val coarse = ContextCompat.checkSelfPermission(
                        ctx,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!fine && !coarse) {
                        locationPermission.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                }
            }

            // 嗅探总开关：设置页与嗅探面板头部是同一个键。关闭时立即停掉活动页面的钩子/探测/提示；
            // 开启时给当前文档补注入页面钩子（无需整页重载）。没有活动渲染器时下次回浏览器再应用。
            K.SNIFF_ENABLED.name -> {
                cn.olfact.app.data.SnifferControl.applyEnabled(value == true)
            }

            // 旧「桌面模式」与 UA 切换页的 Windows 桌面预设是同一个状态：
            // 只改 web.desktop 会造成「勾上了但 UA 还是 iPhone/自定义」的假开关。
            K.DESKTOP_MODE.name -> {
                AppSettings.set(
                    K.WEB_UA_PRESET,
                    if (value == true) UaManager.PRESET_WINDOWS else UaManager.PRESET_SYSTEM
                )
                refreshRowStates()
                RuntimeFlags.reloadPagesOnResume = true
            }

            // WebRTC 默认关闭；打开时再向系统申请采集权限，拒绝授权也不回关开关（仍可用数据通道）。
            K.PRIVACY_WEBRTC_ENABLED.name -> {
                if (value == true) requestMediaPermissions()
                RuntimeFlags.reloadPagesOnResume = true
            }

            K.PRIVACY_DO_NOT_TRACK.name -> {
                RuntimeFlags.reloadPagesOnResume = true
            }

            // 这些设置只影响新页面：标记一下，浏览器下次回到前台自动 reload。
            K.TEXT_ZOOM.name, K.NO_IMAGE.name, K.NIGHT_WEB.name, K.JS_ENABLED.name,
            K.PRIVACY_BLOCK_THIRD_PARTY.name, K.PAGE_ZOOM.name, K.DOUBLE_TAP_ZOOM.name -> {
                RuntimeFlags.reloadPagesOnResume = true
            }
        }
        return false
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val ARG_ID = "page_id"
        private const val ARG_HIGHLIGHT = "highlight_title"

        /**
         * @param highlight 设置搜索命中的定位词：行标题精确匹配优先，其次按标题/摘要包含匹配；
         *   都找不到就保持页首。普通入口不传，行为与之前完全一致。
         */
        fun newInstance(id: String, highlight: String? = null) = SettingsPageFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_ID, id)
                putString(ARG_HIGHLIGHT, highlight)
            }
        }
    }

    override fun onDestroyView() {
        parentFragmentManager.removeOnBackStackChangedListener(backStackWatcher)
        rowViews.clear()
        binding = null
        renderedOnce = false
        super.onDestroyView()
    }
}
