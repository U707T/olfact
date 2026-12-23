package cn.olfact.app.ui.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.R
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.data.UaSettings
import cn.olfact.app.ui.download.FileManagerFragment
import cn.olfact.app.ui.settings.pages.AboutFragment
import cn.olfact.app.ui.settings.pages.DevFragment
import cn.olfact.app.ui.settings.pages.DownloaderChooserFragment
import cn.olfact.app.ui.settings.pages.HelpFragment
import cn.olfact.app.ui.settings.pages.LogFragment
import cn.olfact.app.ui.settings.pages.PlayerChooserFragment
import cn.olfact.app.ui.settings.pages.ProtocolFragment
import cn.olfact.app.ui.settings.pages.UaFragment
import cn.olfact.app.ui.tools.HelpContent
import cn.olfact.app.ui.tools.QrShareFragment
import cn.olfact.app.ui.tools.UpdateLogFragment
import cn.olfact.app.ui.tools.WallpaperFragment
import cn.olfact.app.ui.tools.WebDavHelpFragment
import cn.olfact.core.uikit.PageHeader
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.SettingItem
import cn.olfact.download.DownloadPaths
import cn.olfact.web.browser.UaManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/**
 * 二级设置页与全屏页的 Robolectric 渲染 / 行为回归。
 *
 * 覆盖：
 * - [SettingsPageFragment]：PageHeader 24sp 粗体标题 + 返回箭头 + 28dp 底距、10dp 圆角白卡片、
 *   56dp 行高、16sp 标题、15sp 灰色值、复选框样式；basic / appearance / download / sniffer /
 *   privacy 各页的标题与关键行；行内改动即时生效且不整页重建。
 * - 外观页「桌面模式（默认 UA）」与 UA 切换页的 Windows 桌面预设同步（不再假开关）。
 * - 隐私页「允许 WebRTC」默认关闭；打开时申请 CAMERA + RECORD_AUDIO，拒绝授权也不回关；
 *   「请勿跟踪（DNT）」与 WebRTC 都标记返回浏览器后重载。
 * - 行类型：Toggle 点击、Choice 单选后只刷新行值、TextInput 保存后只刷新行值。
 * - 关于 / 帮助 / 协议 / 开发者 / 运行日志 / 下载器与播放器选择 / 文件管理 / 壁纸 /
 *   二维码 / 更新日志 / WebDAV 说明页的渲染与关键交互。
 *
 * 测试直接挂到 [FragmentActivity]（不启动 MainActivity），因此不依赖 [cn.olfact.app.nav.Nav]
 * 的宿主；`Nav.toast` 在无宿主时为 no-op。页面预览图写到 `app/build/preview/settings-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SettingsPagesRenderTest {

    private val previewDir = File("build/preview").apply { mkdirs() }

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
        RuntimeFlags.reloadPagesOnResume = false
        AppLog.clear()
    }

    @After
    fun tearDown() {
        runCatching { ShadowDialog.getShownDialogs().forEach { if (it.isShowing) it.dismiss() } }
        RuntimeFlags.reloadPagesOnResume = false
        AppLog.clear()
        AppSettings.reset()
    }

    // ------------------------------------------------------------------ helpers

    private fun launch(fragment: Fragment): Pair<FragmentActivity, View> {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val container = FrameLayout(activity).apply { id = CONTAINER_ID }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(CONTAINER_ID, fragment)
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return activity to fragment.requireView()
    }

    private fun layout(activity: FragmentActivity, root: View) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, 1080, 2340)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(name: String, activity: FragmentActivity, root: View) {
        runCatching {
            layout(activity, root)
            val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            FileOutputStream(File(previewDir, "settings-$name.png")).use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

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

    private fun rows(root: View): List<SettingItem> = allViews(root).filterIsInstance<SettingItem>()

    private fun row(root: View, title: String): SettingItem =
        rows(root).firstOrNull { it.title == title } ?: error("找不到设置行：$title")

    private fun dp(activity: FragmentActivity, value: Float): Float =
        value * activity.resources.displayMetrics.density

    private fun sp(activity: FragmentActivity, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, activity.resources.displayMetrics)

    private fun groups(root: View): List<SettingGroup> = allViews(root).filterIsInstance<SettingGroup>()

    private fun content(root: View): LinearLayout = root.findViewById(R.id.content)

    private fun sections(root: View): LinearLayout = root.findViewById(R.id.sections)

    // ------------------------------------------------------------ settings pages

    @Test
    fun `二级设置页遵循原版页头与白卡片视觉`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        listOf(
            "basic" to "基本设置",
            "appearance" to "外观/手势",
            "download" to "下载相关",
            "sniffer" to "嗅探和播放器"
        ).forEach { (id, expectedTitle) ->
            val fragment = SettingsPageFragment.newInstance(id)
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            val root = fragment.requireView()
            layout(activity, root)

            // 页头：大标题 24sp 粗体、返回箭头可点、底部留白 28dp。
            val header = allViews(root).filterIsInstance<PageHeader>().single()
            assertEquals("$id 页头标题", expectedTitle, header.title)
            val titleView = allViews(header).filterIsInstance<TextView>().first { it.text == expectedTitle }
            assertEquals("标题应为 24sp", sp(activity, 24f), titleView.textSize, 0.5f)
            assertTrue("标题应为粗体", titleView.typeface.isBold)
            assertEquals("页头底部 28dp 留白", dp(activity, 28f).toInt(), header.paddingBottom)
            val back = allViews(header).filterIsInstance<ImageView>().firstOrNull { it.contentDescription == "返回" }
            assertNotNull("$id 应有返回箭头", back)
            assertTrue("返回箭头应可点", back!!.hasOnClickListeners())

            // 白卡片：10dp 圆角、裁剪波纹、白底（浅色）。
            val cards = groups(root)
            assertTrue("$id 应有白卡片分组", cards.isNotEmpty())
            cards.forEach { card ->
                val bg = card.background as? GradientDrawable ?: error("$id 卡片背景应为 GradientDrawable")
                assertEquals("卡片圆角 10dp", dp(activity, 10f), bg.cornerRadius, 0.5f)
                assertTrue("卡片应裁剪波纹到圆角", card.clipToOutline)
            }

            // 行：最小 56dp、标题 16sp、值 15sp 灰色。
            val items = rows(root)
            assertTrue("$id 应有设置行", items.isNotEmpty())
            val first = items.first()
            assertTrue("$id 行高应 ≥ 56dp，实际 ${first.measuredHeight / activity.resources.displayMetrics.density}dp",
                first.measuredHeight >= dp(activity, 56f).toInt() - 1)
            val rowTexts = allViews(first).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("$id 首行应含标题 ${first.title}", rowTexts.contains(first.title))
            val rowTitle = allViews(first).filterIsInstance<TextView>().first { it.text == first.title }
            assertEquals("$id 行标题 16sp", sp(activity, 16f), rowTitle.textSize, 0.5f)
            first.value?.let { value ->
                val valueView = allViews(first).filterIsInstance<TextView>().first { it.text == value }
                assertEquals("$id 行值 15sp", sp(activity, 15f), valueView.textSize, 0.5f)
            }

            // 卡片在 ScrollView 的 sections 内，且首张卡片之前没有 hero/多余块。
            assertEquals(sections(root), cards.first().parent)
            shadowOf(Looper.getMainLooper()).idle()
            // 每页渲染一张预览（无 UI 断言作用，便于人工比对 docs/refs/18、19、17、15）。
            shot(id, activity, root)

            activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `基本设置页包含原版关键行与复选框样式`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("basic"))
        layout(activity, root)
        val labels = texts(root)
        listOf(
            "启动时恢复标签", "返回不重载", "搜索建议来源", "搜索自动提取剪贴板", "搜索引擎管理",
            "允许网页打开应用", "允许网页获取位置", "历史记录限制", "历史记录继续播放提示",
            "强制新窗口打开", "恢复默认设置"
        ).forEach { assertTrue("基本设置缺少行：$it", labels.contains(it)) }

        // 布尔行是 16dp 勾选框样式（CHECKBOX），不是开关。
        assertEquals(SettingItem.Mode.CHECKBOX, row(root, "返回不重载").mode)
        assertEquals(SettingItem.Mode.CHEVRON, row(root, "启动时恢复标签").mode)
        assertEquals("手动恢复", row(root, "启动时恢复标签").value)

        // 规格里标了 danger 的破坏性动作（如更多设置里的「清除数据（可多选）」）用危险色标题。
        val (activity2, root2) = launch(SettingsPageFragment.newInstance("more"))
        layout(activity2, root2)
        val dangerRow = row(root2, "清除数据（可多选）")
        val dangerTitle = allViews(dangerRow).filterIsInstance<TextView>().first { it.text == "清除数据（可多选）" }
        assertEquals(
            androidx.core.content.ContextCompat.getColor(activity2, R.color.danger),
            dangerTitle.currentTextColor
        )
        // 普通动作（恢复默认设置）不在规格里标 danger，保持常规标题色（确认框才用危险按钮）。
        val normalTitle = allViews(row(root, "恢复默认设置")).filterIsInstance<TextView>()
            .first { it.text == "恢复默认设置" }
        assertTrue(normalTitle.currentTextColor != androidx.core.content.ContextCompat.getColor(activity, R.color.danger))
    }

    @Test
    fun `下载与嗅探页的引擎、目录和播放器行齐全`() {
        val (activity1, root1) = launch(SettingsPageFragment.newInstance("download"))
        layout(activity1, root1)
        val downloadLabels = texts(root1)
        listOf(
            "选择下载器", "单任务线程数", "同时下载任务数", "M3U8 下载线程数", "下载完自动合并",
            "优先使用系统下载器", "自定义下载分块大小", "下载免确认", "完成强提示", "安装包自动清理",
            "仅 Wi-Fi 下载", "下载通知（进度/完成/失败）", "仅充电时下载", "M3U8 广告分片过滤",
            "转存公开目录", "选择转存目录", "下载目录", "清除已完成任务"
        ).forEach { assertTrue("下载相关缺少行：$it", downloadLabels.contains(it)) }
        // 分块大小是 LongChoice，显示「默认（4 MB）」。
        assertEquals("默认（4 MB）", row(root1, "自定义下载分块大小").value)

        val (activity2, root2) = launch(SettingsPageFragment.newInstance("sniffer"))
        layout(activity2, root2)
        val snifferLabels = texts(root2)
        listOf(
            "嗅探总开关", "嗅探提示", "悬浮嗅探浮球", "选择播放器", "默认倍速", "长按倍速", "双击快进/快退",
            "画面比例", "循环方式", "重力感应自动横屏", "允许画中画", "显示跳片头/片尾按钮",
            "片头秒数", "片尾秒数", "定时停止"
        ).forEach { assertTrue("嗅探和播放器缺少行：$it", snifferLabels.contains(it)) }
        // Row.Nav 的当前值放在 summary（副标题），不是 value。
        assertEquals("内置播放器", row(root2, "选择播放器").summary)
        assertEquals("1.0x", row(root2, "默认倍速").value)
    }

    @Test
    fun `勾选布尔行即时落库且不重建整页`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("basic"))
        layout(activity, root)
        val cardBefore = groups(root).first()
        val toggle = row(root, "返回不重载")
        assertTrue("返回不重载默认开启", toggle.isCheckedItem)

        toggle.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse("点击后应立即关闭", AppSettings.get(K.BACK_NO_RELOAD))
        assertFalse(toggle.isCheckedItem)
        assertSame("行内开关不应重建整页卡片", cardBefore, groups(root).first())
        assertEquals("页面不应被重建", 4, groups(root).size)

        toggle.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("再次点击应恢复开启", AppSettings.get(K.BACK_NO_RELOAD))
        assertTrue(toggle.isCheckedItem)
    }

    @Test
    fun `外观页桌面模式与 UA 预设同步且不出现假开关`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("appearance"))
        layout(activity, root)
        val cardBefore = groups(root).first()
        val desktop = row(root, "桌面模式（默认 UA）")
        assertFalse("桌面模式默认关闭", desktop.isCheckedItem)
        assertEquals(UaManager.PRESET_SYSTEM, UaSettings.currentPreset())

        desktop.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("打开桌面模式", AppSettings.get(K.DESKTOP_MODE))
        assertEquals("应同步为 Windows 桌面预设", UaManager.PRESET_WINDOWS, AppSettings.get(K.WEB_UA_PRESET))
        assertEquals(UaManager.PRESET_WINDOWS, UaSettings.currentPreset())
        assertTrue(row(root, "UA 切换（预设 / 自定义）").summary.orEmpty().contains(UaSettings.currentLabel()))
        assertTrue("应标记返回浏览器后重载", RuntimeFlags.reloadPagesOnResume)
        assertSame("切换桌面模式不应整页重建", cardBefore, groups(root).first())

        RuntimeFlags.reloadPagesOnResume = false
        desktop.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(AppSettings.get(K.DESKTOP_MODE))
        assertEquals("关闭桌面模式回到跟随系统", UaManager.PRESET_SYSTEM, AppSettings.get(K.WEB_UA_PRESET))
        assertTrue(RuntimeFlags.reloadPagesOnResume)

        // 从 UA 页选了 iPhone 后再勾「桌面模式」仍应回到 Windows，而不是只改旧键。
        UaSettings.select(UaManager.PRESET_IPHONE)
        desktop.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(UaManager.PRESET_WINDOWS, UaSettings.currentPreset())
        assertEquals(UaManager.PRESET_WINDOWS, AppSettings.get(K.WEB_UA_PRESET))
    }

    @Test
    fun `叠层子页返回时原地同步桌面模式与 UA 摘要`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("appearance"))
        val desktop = row(root, "桌面模式（默认 UA）")
        val ua = row(root, "UA 切换（预设 / 自定义）")
        val fm = activity.supportFragmentManager
        fm.beginTransaction().add(CONTAINER_ID, Fragment()).addToBackStack(null).commit()
        fm.executePendingTransactions()
        UaSettings.select(UaManager.PRESET_WINDOWS)
        assertTrue(fm.popBackStackImmediate())
        assertSame(desktop, row(root, "桌面模式（默认 UA）"))
        assertTrue(desktop.isCheckedItem)
        assertTrue(ua.summary.orEmpty().contains(UaSettings.currentLabel()))
    }

    @Test
    fun `隐私页 WebRTC 默认关闭 开启时申请摄像头麦克风且拒绝不回关`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("privacy"))
        layout(activity, root)
        val labels = texts(root)
        listOf("允许 WebRTC", "请勿跟踪（DNT）", "返回键退出时清除数据", "阻止第三方 Cookie", "清除数据（可多选）").forEach {
            assertTrue("隐私与安全缺少行：$it", labels.contains(it))
        }
        val webrtc = row(root, "允许 WebRTC")
        val dnt = row(root, "请勿跟踪（DNT）")
        assertFalse("WebRTC 默认关闭", webrtc.isCheckedItem)
        assertFalse("默认关闭对应设置为 false", AppSettings.get(K.PRIVACY_WEBRTC_ENABLED))
        assertTrue("DNT 默认开启", dnt.isCheckedItem)

        RuntimeFlags.reloadPagesOnResume = false
        webrtc.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("打开允许 WebRTC", AppSettings.get(K.PRIVACY_WEBRTC_ENABLED))
        assertTrue("应标记返回浏览器后重载", RuntimeFlags.reloadPagesOnResume)
        val request = shadowOf(activity).lastRequestedPermission
        assertNotNull("打开 WebRTC 时应向系统申请采集权限", request)
        val requested = request!!.requestedPermissions.toSet()
        assertTrue("应申请摄像头权限：$requested", requested.contains(android.Manifest.permission.CAMERA))
        assertTrue("应申请麦克风权限：$requested", requested.contains(android.Manifest.permission.RECORD_AUDIO))

        // 用户拒绝授权：开关保持开启（仍可建立数据连接），不因拒绝而回关。
        activity.onRequestPermissionsResult(
            request.requestCode,
            request.requestedPermissions,
            IntArray(request.requestedPermissions.size) { android.content.pm.PackageManager.PERMISSION_DENIED }
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("拒绝授权不应回关开关", webrtc.isCheckedItem)
        assertTrue("拒绝授权不应改设置", AppSettings.get(K.PRIVACY_WEBRTC_ENABLED))

        webrtc.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(AppSettings.get(K.PRIVACY_WEBRTC_ENABLED))
        webrtc.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(AppSettings.get(K.PRIVACY_WEBRTC_ENABLED))

        RuntimeFlags.reloadPagesOnResume = false
        dnt.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(AppSettings.get(K.PRIVACY_DO_NOT_TRACK))
        assertTrue("DNT 改动也应标记重载", RuntimeFlags.reloadPagesOnResume)
    }

    @Test
    fun `单选行更新值而不重建页面`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("basic"))
        layout(activity, root)
        val cardBefore = groups(root).first()
        val restore = row(root, "启动时恢复标签")
        assertEquals("手动恢复", restore.value)

        restore.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("点击单选行应弹选择框", dialog)
        val option = allViews(dialog.window!!.decorView).filterIsInstance<TextView>()
            .first { it.text.toString() == "不恢复" }
        option.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("never", AppSettings.get(K.RESTORE_TABS))
        assertEquals("行值应就地刷新", "不恢复", restore.value)
        assertSame("单选后不应整页重建", cardBefore, groups(root).first())
    }

    @Test
    fun `文本输入保存后就地更新行值`() {
        val (activity, root) = launch(SettingsPageFragment.newInstance("search"))
        layout(activity, root)
        val cardBefore = groups(root).first()
        val templateRow = row(root, "自定义模板")
        assertEquals("未设置", templateRow.value)

        templateRow.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("点击文本行应弹输入框", dialog)
        val edit = allViews(dialog.window!!.decorView).filterIsInstance<EditText>().first()
        edit.setText("https://example.com/search?q=%s")
        val confirm = allViews(dialog.window!!.decorView).filterIsInstance<TextView>()
            .first { it.text.toString() == "确定" }
        confirm.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("https://example.com/search?q=%s", AppSettings.get(K.SEARCH_CUSTOM))
        assertEquals("https://example.com/search?q=%s", templateRow.value)
        assertSame("保存后不应整页重建", cardBefore, groups(root).first())
    }

    // ------------------------------------------------------------- about & help

    @Test
    fun `关于页去掉品牌大图并保留版本更新与协议入口`() {
        val (activity, root) = launch(AboutFragment())
        layout(activity, root)
        shot("about", activity, root)

        val header = allViews(root).filterIsInstance<PageHeader>().single()
        assertEquals("关于与帮助", header.title)
        val body = content(root)
        // SettingItem 内部有隐藏的 iconView，这里只检查可见图片：不应再有品牌大图 hero。
        assertTrue("正文不应再出现可见的品牌大图 hero", allViews(body).filterIsInstance<ImageView>().none { it.visibility == View.VISIBLE })
        assertTrue("正文首块应是白卡片", body.getChildAt(0) is SettingGroup)

        val labels = texts(root)
        listOf(
            "当前版本：${cn.olfact.app.BuildConfig.VERSION_NAME}", "检查更新", "自动检查更新", "新版地址",
            "开源地址", "使用协议", "隐私政策", "开源许可", "问题反馈", "设为默认浏览器",
            "构建信息", "UA 切换", "WebRTC 与隐私"
        ).forEach { assertTrue("关于页缺少：$it", labels.contains(it)) }

        val versionRow = row(root, "当前版本：${cn.olfact.app.BuildConfig.VERSION_NAME}")
        assertEquals("更新日志", versionRow.value)
        assertEquals(SettingItem.Mode.CHEVRON, versionRow.mode)
        // 新版地址行不能把长 URL 放进 value：value 是单行，会把标题列挤成单字换行。
        val releaseRow = row(root, "新版地址")
        assertEquals("打开发布页", releaseRow.value)
        assertTrue("发布页 URL 应放在 summary：${releaseRow.summary}", releaseRow.summary.orEmpty().contains("github.com/U707T/olfact/releases"))
        // 文案如实反映当前默认状态与 UA 预设。
        assertEquals("WebRTC 已关闭", row(root, "WebRTC 与隐私").value)
        assertEquals(UaSettings.currentLabel(), row(root, "UA 切换").value)
        assertTrue("关于页第一张卡是版本与更新", groups(root).first().isAncestorOfOrSelf(versionRow))
    }

    @Test
    fun `帮助页展示新增 UA WebRTC 与脚本条目并支持搜索`() {
        val (activity, root) = launch(HelpFragment())
        layout(activity, root)
        shot("help", activity, root)

        val header = allViews(root).filterIsInstance<PageHeader>().single()
        assertEquals("帮助中心", header.title)
        val allText = texts(root).joinToString("\n")
        listOf(
            "UA 切换（桌面/手机/平板/iPhone/iPad）",
            "关闭 WebRTC（默认关闭）",
            "油猴脚本兼容（GM_* 接口）"
        ).forEach { assertTrue("帮助页应包含新条目：$it", allText.contains(it)) }
        // 帮助正文与标题都在白卡片内，而不是散落的灰字。
        val body = content(root)
        val webrtcBody = allViews(body).filterIsInstance<TextView>().first { it.text.contains("RTCPeerConnection") }
        assertTrue("帮助正文应位于白卡片内", webrtcBody.parent is SettingGroup)

        val search = allViews(root).filterIsInstance<EditText>().single()
        search.setText("WebRTC")
        shadowOf(Looper.getMainLooper()).idle()
        val filtered = texts(root).joinToString("\n")
        assertTrue("搜索 WebRTC 应命中新条目", filtered.contains("关闭 WebRTC（默认关闭）"))
        assertFalse("搜索 WebRTC 不应再显示无关条目", filtered.contains("油猴脚本兼容（GM_* 接口）"))
        // 清空按钮出现，点一下恢复完整列表。
        val clear = allViews(root).filterIsInstance<TextView>().first { it.text.toString() == "清空" }
        assertEquals(View.VISIBLE, clear.visibility)
        clear.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", search.text.toString())
        assertEquals(View.GONE, clear.visibility)
        assertTrue(texts(root).joinToString("\n").contains("油猴脚本兼容（GM_* 接口）"))

        // 搜不到时给出空态提示，而不是空白。
        search.setText("zzz-no-such-help")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(root).joinToString("\n").contains("没有匹配「zzz-no-such-help」的帮助内容"))
    }

    @Test
    fun `帮助内容覆盖 UA WebRTC 与 GM 兼容且关键词可检索`() {
        val all = (HelpContent.USAGE + HelpContent.FAQ + HelpContent.GUIDE)
        fun find(keyword: String) = all.filter {
            it.title.contains(keyword, ignoreCase = true) || it.body.contains(keyword, ignoreCase = true)
        }
        assertTrue("应有 UA 切换帮助", find("UA 切换").isNotEmpty())
        assertTrue("应有 WebRTC 帮助", find("WebRTC").isNotEmpty())
        assertTrue("应有 GM_* 帮助", find("GM_xmlhttpRequest").isNotEmpty())
        assertTrue("应说明 WebRTC 默认关闭", find("默认关闭").any { it.body.contains("WebRTC") })
        assertTrue("应说明按站点 UA 优先级", find("UA").any { it.body.contains("站点") && it.body.contains("优先") })
        // 旧的错误文案不再出现：应用实际申请定位权限且定位由设置控制。
        assertFalse("不应再声称应用不申请定位权限", all.any { it.body.contains("不申请或提供网页定位权限") })
        // 帮助入口文案要与实际设置路径一致（主页壁纸入口在「主页壁纸与图标颜色」）。
        assertTrue(find("壁纸").any { it.body.contains("主页壁纸与图标颜色") })
    }

    @Test
    fun `协议与说明页统一使用白卡片`() {
        val (activity1, root1) = launch(ProtocolFragment.newInstance("privacy"))
        layout(activity1, root1)
        assertEquals("隐私政策", allViews(root1).filterIsInstance<PageHeader>().single().title)
        assertTrue("协议正文应在白卡片内", groups(root1).isNotEmpty())
        val privacyText = texts(root1).joinToString("\n")
        assertTrue("隐私政策应如实说明 WebRTC 默认关闭", privacyText.contains("WebRTC：默认关闭"))
        assertTrue("隐私政策应说明麦克风权限", privacyText.contains("麦克风"))
        assertFalse("隐私政策不应再声称不申请定位权限", privacyText.contains("不申请或提供网页定位权限"))

        val (activity2, root2) = launch(ProtocolFragment.newInstance("licenses"))
        layout(activity2, root2)
        assertEquals("开源许可", allViews(root2).filterIsInstance<PageHeader>().single().title)
        val licenseText = texts(root2).joinToString("\n")
        listOf("AndroidX", "OkHttp", "Media3", "ZXing", "CameraX", "adblock-rust").forEach {
            assertTrue("开源许可应列出 $it", licenseText.contains(it))
        }
        assertFalse("不应列出未引入的 Coil", licenseText.contains("Coil"))

        val (activity3, root3) = launch(ProtocolFragment.newInstance("terms"))
        layout(activity3, root3)
        assertEquals("用户协议", allViews(root3).filterIsInstance<PageHeader>().single().title)
    }

    // ----------------------------------------------------------- chooser pages

    @Test
    fun `下载器选择页展示真实选项 勾选即时持久化且无外部应用时给出空态`() {
        val (activity, root) = launch(DownloaderChooserFragment())
        layout(activity, root)
        val labels = texts(root)
        assertTrue(labels.contains("内置下载器（推荐）"))
        assertTrue(labels.contains("系统下载器"))
        assertTrue(labels.contains("由系统选择（每次弹出应用列表）"))
        assertTrue("没有外部下载器时应给出说明", texts(root).joinToString("\n").contains("没列出具体下载器"))
        assertFalse("不应列出未安装的外部下载器", labels.any { it.contains("迅雷") || it.contains("ADM") })

        val cardBefore = groups(root).first()
        val builtin = row(root, "内置下载器（推荐）")
        val system = row(root, "系统下载器")
        val external = row(root, "由系统选择（每次弹出应用列表）")
        assertTrue(builtin.isCheckedItem)
        assertFalse(system.isCheckedItem)
        assertFalse(external.isCheckedItem)

        system.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("system", AppSettings.get(K.DL_DOWNLOADER))
        assertEquals("", AppSettings.get(K.DL_EXTERNAL_PKG))
        assertFalse("旧选中项应取消勾选", builtin.isCheckedItem)
        assertTrue(system.isCheckedItem)
        assertSame("点选不应整页重建", cardBefore, groups(root).first())
        assertEquals("系统下载器", row(root, "下载器").value)

        external.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("external", AppSettings.get(K.DL_DOWNLOADER))
        assertTrue(external.isCheckedItem)
        assertFalse(system.isCheckedItem)
        assertEquals("外部下载器", row(root, "下载器").value)

        // 重新进入页面（重新构建 Fragment）后选中态仍来自持久化设置。
        val (_, root2) = launch(DownloaderChooserFragment())
        assertTrue(row(root2, "由系统选择（每次弹出应用列表）").isCheckedItem)
        assertEquals("外部下载器", row(root2, "下载器").value)
    }

    @Test
    fun `播放器选择页展示真实选项 勾选即时持久化且无外部应用时给出空态`() {
        val (activity, root) = launch(PlayerChooserFragment())
        layout(activity, root)
        val labels = texts(root)
        assertTrue(labels.contains("内置播放器（推荐）"))
        assertTrue(labels.contains("由系统选择（每次弹出应用列表）"))
        assertTrue("没有外部播放器时应给出说明", texts(root).joinToString("\n").contains("没列出具体播放器"))
        assertFalse("不应列出未安装的外部播放器", labels.any { it.contains("MX Player") || it.contains("VLC") })

        val cardBefore = groups(root).first()
        val builtin = row(root, "内置播放器（推荐）")
        val external = row(root, "由系统选择（每次弹出应用列表）")
        assertTrue(builtin.isCheckedItem)

        external.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("external", AppSettings.get(K.PLAYER_BACKEND))
        assertEquals("", AppSettings.get(K.PLAYER_EXTERNAL))
        assertFalse(builtin.isCheckedItem)
        assertTrue(external.isCheckedItem)
        assertSame("点选不应整页重建", cardBefore, groups(root).first())
        assertEquals("外部播放器", row(root, "播放器").value)

        val (_, root2) = launch(PlayerChooserFragment())
        assertTrue(row(root2, "由系统选择（每次弹出应用列表）").isCheckedItem)
        assertEquals("外部播放器", row(root2, "播放器").value)
    }

    // ------------------------------------------------------- other full-screen

    @Test
    fun `开发者选项的日志入口不依赖开发者模式`() {
        val (activity, root) = launch(DevFragment())
        layout(activity, root)
        assertEquals("开发者选项", allViews(root).filterIsInstance<PageHeader>().single().title)
        val labels = texts(root)
        assertTrue("未开开发者模式也应有运行日志入口", labels.contains("运行日志"))
        assertTrue(labels.contains("清空运行日志"))
        assertFalse("未开开发者模式不显示日志级别", labels.contains("日志级别"))
        assertFalse(labels.contains("网页请求日志"))

        val dev = row(root, "开发者模式")
        assertFalse(dev.isCheckedItem)
        dev.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(AppSettings.get(K.DEV_MODE))
        val labelsAfter = texts(root)
        assertTrue("开启后显示日志级别", labelsAfter.contains("日志级别"))
        assertTrue("开启后显示网页请求日志", labelsAfter.contains("网页请求日志"))
        assertTrue("开启后仍有运行日志入口", labelsAfter.contains("运行日志"))
        assertEquals("常规", row(root, "日志级别").value)
    }

    @Test
    fun `运行日志页按级别过滤且空态有说明`() {
        AppSettings.set(K.LOG_LEVEL, "debug")
        AppLog.d("test", "debug-visible-only")
        AppLog.w("test", "warn-visible")
        AppLog.e("test", "error-visible")
        val (activity, root) = launch(LogFragment())
        layout(activity, root)
        assertEquals("运行日志", allViews(root).filterIsInstance<PageHeader>().single().title)
        val initial = texts(root).joinToString("\n")
        assertTrue(initial.contains("debug-visible-only"))
        assertTrue(initial.contains("warn-visible"))
        assertTrue(initial.contains("error-visible"))
        assertTrue("日志应放在白卡片内", groups(root).isNotEmpty())

        val errorChip = allViews(root).filterIsInstance<TextView>().first { it.text.toString() == "错误" }
        errorChip.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val filtered = texts(root).joinToString("\n")
        assertTrue(filtered.contains("error-visible"))
        assertFalse("错误级别不应显示 debug", filtered.contains("debug-visible-only"))
        assertFalse("错误级别不应显示 warn", filtered.contains("warn-visible"))

        AppLog.clear()
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()
        // 全部清空后，停在「错误」筛选也应显示「暂无日志」。
        assertTrue(texts(root).joinToString("\n").contains("暂无日志"))

        // 只有 DEBUG 日志、仍停在「错误」筛选：空态应说明是当前级别下没有日志。
        AppLog.d("test", "debug-only-again")
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()
        assertTrue(texts(root).joinToString("\n").contains("当前级别下没有日志"))
        val allChip = allViews(root).filterIsInstance<TextView>().first { it.text.toString() == "全部" }
        allChip.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(root).joinToString("\n").contains("debug-only-again"))
    }

    @Test
    fun `文件管理页展示下载目录内容与下载后处理入口`() {
        val ctx: android.content.Context = ApplicationProvider.getApplicationContext()
        val rootDir = DownloadPaths.downloadsRoot(ctx).also { it.mkdirs() }
        val demo = File(rootDir, "demo.txt").apply { writeText("hello") }
        try {
            val (activity, root) = launch(FileManagerFragment())
            layout(activity, root)
            val header = allViews(root).filterIsInstance<PageHeader>().single()
            assertEquals("文件管理", header.title)
            val labels = texts(root)
            assertTrue(labels.contains("demo.txt"))
            assertTrue(labels.contains("复制完整路径"))
            assertTrue(labels.contains("自动转存公开目录"))
            assertTrue(labels.contains("安装包自动清理"))
            assertTrue("文件列表应在白卡片内", groups(root).isNotEmpty())
        } finally {
            demo.delete()
        }
    }

    @Test
    fun `壁纸页与二维码页可正常渲染`() {
        val (activity, root) = launch(WallpaperFragment())
        layout(activity, root)
        assertEquals("主页壁纸", allViews(root).filterIsInstance<PageHeader>().single().title)
        val labels = texts(root)
        listOf("主页背景壁纸", "主页图标颜色", "主页随机壁纸", "导入壁纸").forEach {
            assertTrue("壁纸页缺少：$it", labels.contains(it))
        }
        assertTrue(texts(root).joinToString("\n").contains("共 0 张壁纸"))
        assertEquals(SettingItem.Mode.CHECKBOX, row(root, "主页随机壁纸").mode)

        val (_, qrRoot) = launch(QrShareFragment.newInstance("https://example.com/path?q=1"))
        layout(activity, qrRoot)
        assertEquals("二维码分享", allViews(qrRoot).filterIsInstance<PageHeader>().single().title)
        val qrImage = allViews(qrRoot).filterIsInstance<ImageView>().firstOrNull { it.contentDescription == "页面二维码" }
        assertNotNull("应生成页面二维码图", qrImage)
        assertNotNull(qrImage!!.drawable)
        val qrTexts = texts(qrRoot)
        assertTrue(qrTexts.contains("复制链接"))
        assertTrue(qrTexts.contains("分享"))
        assertTrue(qrTexts.contains("https://example.com/path?q=1"))

        val (_, emptyRoot) = launch(QrShareFragment.newInstance(""))
        layout(activity, emptyRoot)
        val emptyTexts = texts(emptyRoot)
        assertTrue("无地址时给出空态而不是空白二维码", emptyTexts.any { it.contains("没有可分享的地址") || it.contains("地址过长") })
        assertFalse("无地址时不应给复制/分享按钮（否则只会复制空串）", emptyTexts.contains("复制链接") || emptyTexts.contains("分享"))
    }

    @Test
    fun `更新日志与 WebDAV 说明页渲染`() {
        val (activity, root) = launch(UpdateLogFragment.newInstance())
        layout(activity, root)
        assertEquals("更新日志", allViews(root).filterIsInstance<PageHeader>().single().title)
        assertTrue("应读到打包的 CHANGELOG.md", texts(root).joinToString("\n").contains("更新日志"))

        val (_, davRoot) = launch(WebDavHelpFragment.newInstance())
        layout(activity, davRoot)
        assertEquals("使用说明", allViews(davRoot).filterIsInstance<PageHeader>().single().title)
        val davText = texts(davRoot).joinToString("\n")
        assertTrue(davText.contains("WebDAV 备份可以把"))
        assertTrue(davText.contains("备份文件标识"))
    }

    @Test
    fun `UA 面板页使用统一页头并可展示当前 UA`() {
        val (activity, root) = launch(UaFragment())
        layout(activity, root)
        val all = texts(root).joinToString("\n")
        assertTrue("UA 页应有标题 UA 切换", all.contains("UA 切换"))
        assertTrue("UA 页应展示当前 UA", all.contains("当前 UA"))
        assertTrue("UA 页应列出预设", all.contains("跟随系统") && all.contains("Android 手机"))
        assertTrue("UA 页应提供按站点设置入口", all.contains("按站点设置"))
        assertNotNull(activity)
    }

    // -------------------------------------------------------------- small utils

    private fun View.isAncestorOfOrSelf(other: View): Boolean {
        var current: android.view.ViewParent? = other.parent
        while (current != null) {
            if (current === this) return true
            current = current.parent
        }
        return other === this
    }

    private companion object {
        const val CONTAINER_ID = 0x0F0F02
    }
}
