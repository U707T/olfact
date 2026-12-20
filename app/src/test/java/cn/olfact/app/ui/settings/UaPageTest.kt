package cn.olfact.app.ui.settings

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.data.UaSettings
import cn.olfact.app.ui.settings.pages.MAX_CUSTOM_UA_LENGTH
import cn.olfact.app.ui.settings.pages.SiteConfigsFragment
import cn.olfact.app.ui.settings.pages.UaFragment
import cn.olfact.app.ui.settings.pages.validateCustomUa
import cn.olfact.web.browser.UaManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * UA 切换页（[UaFragment]）Robolectric 回归：
 *
 * - 页头标题「UA 切换」、8 个预设文案与「当前 UA」卡片齐全；
 * - 当前选中项有勾选标记（tag `ua-check-<id>`），点击其他预设后立即写入设置并切换勾选；
 * - 点击「自定义」弹出输入框，校验（空 / 超长 / 换行被拦下；空格括号分号放行），保存后选中自定义并展示该 UA；
 * - 「按站点设置」行存在且点击后进入 [SiteConfigsFragment]（真实 MainActivity + Nav）；
 * - 旧安装只有桌面模式时，页面初始勾选 Windows 预设，且展示的当前 UA 是桌面 UA。
 *
 * 注意：这里初始化真实 [AppSettings]（DataStore 在 Robolectric 临时目录），并在结束 reset，
 * 与 [AiQuickConfigTest] 的用法一致。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class UaPageTest {

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
        RuntimeFlags.reloadPagesOnResume = false
        idle()
    }

    @After
    fun tearDown() {
        runCatching {
            ShadowDialog.getShownDialogs().forEach { if (it.isShowing) it.dismiss() }
        }
        AppSettings.reset()
        RuntimeFlags.reloadPagesOnResume = false
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun texts(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun attach(activity: FragmentActivity, fragment: UaFragment): View {
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()
        return fragment.requireView()
    }

    private fun row(root: View, presetId: String): View =
        allViews(root).firstOrNull { it.tag == "ua-preset-$presetId" }
            ?: error("找不到预设行：$presetId")

    private fun checked(root: View, presetId: String): Boolean =
        allViews(root).any { it.tag == "ua-check-$presetId" }

    private fun currentUa(root: View): TextView =
        allViews(root).filterIsInstance<TextView>().first { it.tag == "ua-current-ua" }

    private fun currentLabel(root: View): TextView =
        allViews(root).filterIsInstance<TextView>().first { it.tag == "ua-current-label" }

    // ------------------------------------------------------------------ 渲染与选中态

    @Test
    fun rendersTitleAllPresetsAndCurrentUaCard() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, UaFragment())

        val all = texts(root)
        assertTrue("页头标题应为「UA 切换」", all.contains("UA 切换"))
        listOf(
            "跟随系统", "Android 手机", "Android 平板", "iPhone", "iPad",
            "桌面（Windows）", "桌面（macOS）", "自定义"
        ).forEach { label ->
            assertTrue("应展示预设「$label」，实际=$all", all.contains(label))
        }
        assertTrue("应有「当前 UA」卡片标题", all.contains("当前 UA"))
        assertTrue("应有「按站点设置」入口", all.contains("按站点设置"))

        // 默认跟随系统：选中项有勾选标记，其余没有。
        assertTrue("默认应勾选跟随系统", checked(root, UaManager.PRESET_SYSTEM))
        assertFalse("默认不应勾选 iPhone", checked(root, UaManager.PRESET_IPHONE))
        assertEquals("跟随系统", currentLabel(root).text.toString())
        val ua = currentUa(root).text.toString()
        assertTrue("当前 UA 不应为空，实际=$ua", ua.isNotBlank())
        assertTrue("当前 UA 文本应可长按选中复制", currentUa(root).isTextSelectable)

        // 选中行的 contentDescription 带「已选中」，未选中的不带。
        assertEquals("跟随系统，已选中", row(root, UaManager.PRESET_SYSTEM).contentDescription)
        assertEquals("iPhone", row(root, UaManager.PRESET_IPHONE).contentDescription)
        assertEquals(8, allViews(root).count { it.tag?.toString()?.startsWith("ua-preset-") == true })
    }

    @Test
    fun tappingPresetAppliesImmediatelyAndMovesCheck() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, UaFragment())

        row(root, UaManager.PRESET_IPHONE).performClick()
        idle()

        assertEquals("点击预设应立即写入", UaManager.PRESET_IPHONE, AppSettings.get(K.WEB_UA_PRESET))
        assertTrue("选择预设应置刷新标记", RuntimeFlags.reloadPagesOnResume)
        assertFalse("旧桌面开关应同步关闭", AppSettings.get(K.DESKTOP_MODE))
        assertTrue("iPhone 应显示勾选", checked(root, UaManager.PRESET_IPHONE))
        assertFalse("跟随系统不再勾选", checked(root, UaManager.PRESET_SYSTEM))
        assertEquals("iPhone", currentLabel(root).text.toString())
        assertTrue("当前 UA 应切到 iPhone", currentUa(root).text.toString().contains("iPhone"))

        // 再点 Windows 桌面预设：勾选移动、旧桌面开关同步为 true、当前 UA 为桌面 UA。
        row(root, UaManager.PRESET_WINDOWS).performClick()
        idle()
        assertEquals(UaManager.PRESET_WINDOWS, AppSettings.get(K.WEB_UA_PRESET))
        assertTrue(AppSettings.get(K.DESKTOP_MODE))
        assertTrue(checked(root, UaManager.PRESET_WINDOWS))
        assertEquals("桌面（Windows）", currentLabel(root).text.toString())
        assertEquals(UaManager.DESKTOP_UA, currentUa(root).text.toString())
    }

    @Test
    fun legacyDesktopInstallShowsWindowsPresetSelected() {
        // 模拟旧安装：只有 web.desktop=true，没有 web.ua_preset。
        AppSettings.set(K.DESKTOP_MODE, true)
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, UaFragment())
        assertTrue("旧桌面安装应勾选 Windows 预设", checked(root, UaManager.PRESET_WINDOWS))
        assertEquals("桌面（Windows）", currentLabel(root).text.toString())
        assertEquals(UaManager.DESKTOP_UA, currentUa(root).text.toString())
    }

    // ------------------------------------------------------------------ 自定义 UA

    @Test
    fun customDialogValidatesThenSavesAndSelectsCustom() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, UaFragment())

        row(root, UaManager.PRESET_CUSTOM).performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("点击「自定义」应弹出输入框", dialog)
        assertTrue(dialog.isShowing)
        val decor = dialog.window!!.decorView
        val edit = allViews(decor).filterIsInstance<EditText>().firstOrNull()
            ?: error("自定义 UA 对话框里应有输入框")
        assertTrue("对话框应带「自定义 UA」标题", texts(decor).contains("自定义 UA"))

        // 空值：被拦下，不关闭、不写设置。（Dialogs 是自绘按钮行而非 AlertDialog，按文案找「确定」。）
        texts(decor).let { all ->
            assertTrue("对话框应有确定按钮", all.contains("确定"))
        }
        allViews(decor).filterIsInstance<TextView>().first { it.text.toString() == "确定" }.performClick()
        idle()
        assertTrue("空 UA 不应关闭对话框", dialog.isShowing)
        assertNotNull("空 UA 应显示错误提示", edit.error)
        assertEquals("", AppSettings.get(K.WEB_UA_PRESET))

        // 超长：被拦下。
        edit.setText("A".repeat(MAX_CUSTOM_UA_LENGTH + 1))
        allViews(decor).filterIsInstance<TextView>().first { it.text.toString() == "确定" }.performClick()
        idle()
        assertTrue("超长 UA 不应关闭对话框", dialog.isShowing)
        assertTrue("超长错误应提示上限", edit.error.toString().contains(MAX_CUSTOM_UA_LENGTH.toString()))

        // 含换行的脏输入：被拦下。
        edit.setText("Mozilla/5.0\nEvil: 1")
        allViews(decor).filterIsInstance<TextView>().first { it.text.toString() == "确定" }.performClick()
        idle()
        assertTrue("换行输入不应关闭对话框", dialog.isShowing)

        // 合法 UA：包含空格、括号、分号、逗号、斜杠；保存后选中自定义并展示。
        val custom = "Mozilla/5.0 (Linux; Android 14; Pixel 8; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/126.0.0.0 Mobile Safari/537.36 MyApp/1.0"
        edit.setText(custom)
        allViews(decor).filterIsInstance<TextView>().first { it.text.toString() == "确定" }.performClick()
        idle()

        assertFalse("合法 UA 保存后应关闭对话框", dialog.isShowing)
        assertEquals("保存后应选中自定义预设", UaManager.PRESET_CUSTOM, AppSettings.get(K.WEB_UA_PRESET))
        assertEquals("自定义 UA 应原样保存（仅去首尾空白）", custom, AppSettings.get(K.WEB_CUSTOM_UA))
        assertTrue("应置刷新标记", RuntimeFlags.reloadPagesOnResume)
        assertTrue("自定义行应显示勾选", checked(root, UaManager.PRESET_CUSTOM))
        assertFalse("原选中项不再勾选", checked(root, UaManager.PRESET_SYSTEM))
        assertEquals("自定义", currentLabel(root).text.toString())
        assertEquals(custom, currentUa(root).text.toString())
    }

    @Test
    fun customValidationAllowsUaPunctuationAndRejectsBlankOversizeControl() {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        assertNull("含空格/括号/分号的正常 UA 应通过", validateCustomUa(ua))
        assertNull("恰好 1024 字符应通过", validateCustomUa("x".repeat(MAX_CUSTOM_UA_LENGTH)))
        assertEquals("请输入 UA", validateCustomUa(""))
        assertEquals("请输入 UA", validateCustomUa("   \t "))
        assertTrue(
            "超过上限应拒绝",
            validateCustomUa("x".repeat(MAX_CUSTOM_UA_LENGTH + 1))!!.contains("不能超过")
        )
        assertTrue("换行应拒绝", validateCustomUa("Mozilla/5.0\nEvil")!!.contains("控制字符"))
        assertTrue("制表符应拒绝", validateCustomUa("Mozilla/5.0\tEvil")!!.contains("控制字符"))
    }

    @Test
    fun customMissingShowsHintAndSelectingCustomAgainOpensPrefilledDialog() {
        // 预设为 custom 但自定义值为空（旧脏数据/手动写入）。
        AppSettings.set(K.WEB_UA_PRESET, UaManager.PRESET_CUSTOM)
        AppSettings.set(K.WEB_CUSTOM_UA, "")
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, UaFragment())
        assertTrue("自定义行应显示勾选", checked(root, UaManager.PRESET_CUSTOM))
        assertEquals("自定义（未填写）", currentLabel(root).text.toString())
        assertTrue(
            "应提示尚未填写并回落系统 UA",
            texts(root).any { it.contains("尚未填写") }
        )
        // 当前 UA 回落系统默认移动 UA（非空）。
        assertTrue(currentUa(root).text.toString().isNotBlank())

        // 再点自定义：打开输入框，初始值为空。
        row(root, UaManager.PRESET_CUSTOM).performClick()
        idle()
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        val edit = allViews(decor).filterIsInstance<EditText>().first()
        assertEquals("", edit.text.toString())
        // 取消不会改变状态。
        allViews(decor).filterIsInstance<TextView>().first { it.text.toString() == "取消" }.performClick()
        idle()
        assertEquals(UaManager.PRESET_CUSTOM, AppSettings.get(K.WEB_UA_PRESET))
    }

    @Test
    fun customDialogPrefillsExistingUa() {
        val existing = "ExistingAgent/3.0 (Linux; Android 14; Pixel 8)"
        UaSettings.select(UaManager.PRESET_CUSTOM, existing)
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, UaFragment())
        row(root, UaManager.PRESET_CUSTOM).performClick()
        idle()
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        val edit = allViews(decor).filterIsInstance<EditText>().first()
        assertEquals("已有自定义 UA 应回填到输入框", existing, edit.text.toString())
    }

    // ------------------------------------------------------------------ 导航与入口

    @Test
    fun siteSettingsRowNavigatesToSiteConfigs() {
        val activity = Robolectric.buildActivity(cn.olfact.app.MainActivity::class.java).setup().get()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        // 从真实 Nav 栈打开 UA 切换页（主菜单/设置首页走的就是这条覆盖层路由）。
        cn.olfact.app.nav.Nav.pushOverlay(UaFragment())
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        val root = cn.olfact.app.nav.Nav.current()!!.requireView()

        val siteRow = allViews(root).firstOrNull { it.tag == "ua-site-settings" }
            ?: error("找不到「按站点设置」行")
        siteRow.performClick()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        assertTrue(
            "点击「按站点设置」应进入 SiteConfigsFragment，实际=${cn.olfact.app.nav.Nav.current()}",
            cn.olfact.app.nav.Nav.current() is SiteConfigsFragment
        )
    }

    @Test
    fun mainMenuUaEntryOpensUaSwitchPageAndKeeps15Labels() {
        val labels = cn.olfact.app.menu.MainMenuSheet.itemLabels()
        assertEquals(15, labels.size)
        assertEquals("UA标识", labels[6])

        val activity = Robolectric.buildActivity(cn.olfact.app.MainActivity::class.java).setup().get()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        cn.olfact.app.nav.Nav.pushOverlay(UaFragment())
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        assertTrue(
            "主菜单 UA 入口应打开 UaFragment",
            cn.olfact.app.nav.Nav.current() is UaFragment
        )
        // 再点一次同一入口：Nav.toggleOverlay 应把面板收起，而不是叠第二层。
        cn.olfact.app.nav.Nav.toggleOverlay(UaFragment()) { it is UaFragment }
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        assertFalse(
            "再次点击 UA 入口应收起面板",
            cn.olfact.app.nav.Nav.current() is UaFragment
        )
    }

    @Test
    fun settingsHomeUaEntryOpensUaSwitchPage() {
        val activity = Robolectric.buildActivity(cn.olfact.app.MainActivity::class.java).setup().get()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        cn.olfact.app.nav.Nav.openSettings()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        val settings = cn.olfact.app.nav.Nav.current() as SettingsFragment
        val title = allViews(settings.requireView()).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "UA 管理" }
            ?: error("设置首页应有「UA 管理」入口")
        // 文案在 SettingsRowView 的标题子 View 上，点击整行（最近的可点击祖先）。
        var clickable: View? = title
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent as? View
        }
        assertNotNull("「UA 管理」行应可点击", clickable)
        clickable!!.performClick()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        assertTrue(
            "设置首页「UA 管理」应打开 UaFragment，实际=${cn.olfact.app.nav.Nav.current()}",
            cn.olfact.app.nav.Nav.current() is UaFragment
        )
    }

    @Test
    fun siteConfigStoreRoundTripsUaPresetAndKeepsLegacyFields() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = cn.olfact.web.browser.SiteConfigStore(ctx)
        val host = "uap-roundtrip.example"
        kotlinx.coroutines.runBlocking {
            // 只设 UA 预设的站点必须被保留（不能因 isDefault 被当成默认配置删掉）。
            store.update(
                cn.olfact.web.browser.SiteConfig(
                    host = host,
                    uaPreset = UaManager.PRESET_IPHONE,
                    customUa = "SiteCustom/1.0",
                    desktopMode = true
                )
            )
            val loaded = store.configFor(host)
            assertEquals("站点 UA 预设应持久化到 uap 字段并读回", UaManager.PRESET_IPHONE, loaded.uaPreset)
            assertEquals("旧自定义 UA 字段应保留", "SiteCustom/1.0", loaded.customUa)
            assertEquals("旧桌面三态字段应保留", true, loaded.desktopMode)

            // 只设 UA 预设（其余跟随全局）：同样必须保留。
            val presetOnly = "uap-only.example"
            store.update(cn.olfact.web.browser.SiteConfig(host = presetOnly, uaPreset = UaManager.PRESET_WINDOWS))
            assertEquals(UaManager.PRESET_WINDOWS, store.configFor(presetOnly).uaPreset)

            // 删除该站点后回到跟随全局。
            store.remove(presetOnly)
            assertEquals(null, store.configFor(presetOnly).uaPreset)
            store.remove(host)
        }
    }

    @Test
    fun oldUaSpecStaysSafeAndConsistentWithNewPage() {
        // 旧入口即使还按 build("ua") 打开也不能崩，且内容指向新的 UA 切换页。
        val spec = SettingsSpecs.build("ua")
        assertEquals("UA 切换", spec.title)
        assertTrue(spec.sections.isNotEmpty())
        assertTrue("旧规格里应保留「打开 UA 切换」入口", spec.sections.any { section ->
            section.rows.any { it is Row.Nav && it.title == "打开 UA 切换" }
        })
    }

    @Test
    fun privacySpecContainsWebRtcAndDntTogglesWithHonestSummary() {
        val spec = SettingsSpecs.build("privacy")
        val firstRows = spec.sections.first().rows
        val webrtc = firstRows.filterIsInstance<Row.Toggle>().firstOrNull { it.key == K.PRIVACY_WEBRTC_ENABLED }
        val dnt = firstRows.filterIsInstance<Row.Toggle>().firstOrNull { it.key == K.PRIVACY_DO_NOT_TRACK }
        assertNotNull("隐私页第一张卡应有「允许 WebRTC」", webrtc)
        assertNotNull("隐私页第一张卡应有 DNT 开关", dnt)
        assertEquals("允许 WebRTC", webrtc!!.title)
        assertTrue("WebRTC 说明应写清默认关闭与采集拒绝", webrtc.summary.orEmpty().contains("默认关闭"))
        assertTrue(webrtc.summary.orEmpty().contains("刷新"))
        assertEquals("请勿跟踪（DNT）", dnt!!.title)
        assertTrue(dnt.summary.orEmpty().contains("doNotTrack"))
    }

    @Test
    fun appearanceSpecKeepsLegacyDesktopToggleAndLinksUaPage() {
        val spec = SettingsSpecs.build("appearance")
        val rows = spec.sections.flatMap { it.rows }
        val desktop = rows.filterIsInstance<Row.Toggle>().firstOrNull { it.key == K.DESKTOP_MODE }
        assertNotNull("外观页应保留旧桌面模式开关", desktop)
        assertTrue(
            "桌面模式说明应指向 UA 切换 / Windows 预设",
            desktop!!.summary.orEmpty().contains("Windows 桌面预设")
        )
        assertTrue(
            "外观页应提供「UA 切换」入口",
            rows.any { it is Row.Nav && it.title.contains("UA 切换") }
        )
    }
}
