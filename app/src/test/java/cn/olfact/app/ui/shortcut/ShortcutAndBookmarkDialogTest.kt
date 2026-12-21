package cn.olfact.app.ui.shortcut

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ImageView
import androidx.test.core.app.ApplicationProvider
import androidx.fragment.app.FragmentActivity
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.app.menu.MainMenuSheet
import cn.olfact.app.ui.HomeFragment
import cn.olfact.app.ui.bookmark.BookmarkEditDialog
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.home.HomeShortcutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.FileOutputStream

/**
 * 书签弹窗 → 「添加到主页」→ 快捷方式弹窗 的真实 View 流回归。
 * 用 Robolectric 真正 show Dialog / 点 TextView，不走任何假内存替身。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ShortcutAndBookmarkDialogTest {

    private lateinit var context: Context
    private lateinit var activity: Activity

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        BookmarkStore.clearForTests()
        HomeShortcutStore.clearCacheForTests()
        BrowserSession.resetForTest()
        MainMenuSheet.dismiss()
        File(context.filesDir, "home_shortcuts.json").delete()
        context.getSharedPreferences("bookmark_ui", Context.MODE_PRIVATE).edit().clear().commit()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @Test
    fun realMainMenuAddBookmarkOpensPrefilledEditorAndOnlyConfirmSaves() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        main.supportFragmentManager.executePendingTransactions()
        BrowserSession.open("https://entry.example/path?q=1", "入口页面")

        fun openFromMainMenu(): Dialog {
            MainMenuSheet.show(main)
            shadowOf(Looper.getMainLooper()).idle()
            val menu = ShadowDialog.getLatestDialog()
            val label = findText(menu.window!!.decorView, "加书签")
            assertNotNull("真实主菜单第一格应为「加书签」", label)
            var clickable: View? = label
            while (clickable != null && !clickable.hasOnClickListeners()) {
                clickable = clickable.parent as? View
            }
            assertNotNull("菜单格子应可点击", clickable)
            clickable!!.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            main.supportFragmentManager.executePendingTransactions()
            return ShadowDialog.getLatestDialog()
        }

        val editor = openFromMainMenu()
        assertTrue("点「加书签」应打开编辑器", editor.isShowing)
        val decor = editor.window!!.decorView
        assertEquals("入口页面", decor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_TITLE).text.toString())
        assertEquals(
            "https://entry.example/path?q=1",
            decor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_URL).text.toString()
        )
        decor.findViewWithTag<View>(BookmarkEditDialog.TAG_CANCEL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("取消不应写书签", BookmarkStore.items.isEmpty())
        assertTrue("取消不应写主页快捷方式", HomeShortcutStore.all(context).isEmpty())

        val again = openFromMainMenu()
        val againDecor = again.window!!.decorView
        againDecor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_TITLE).setText("从主菜单保存")
        againDecor.findViewWithTag<CheckBox>(BookmarkEditDialog.TAG_ADD_HOME).isChecked = true
        againDecor.findViewWithTag<View>(BookmarkEditDialog.TAG_CONFIRM).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("从主菜单保存", BookmarkStore.items.single().title)
        assertEquals("https://entry.example/path?q=1", HomeShortcutStore.all(context).single().url)
    }

    @Test
    fun shortcutDialogShowsIconPreviewAndExtractButtonWithoutBreakingTags() {
        val dialog = HomeShortcutDialog.show(activity)
        val decor = dialog.window!!.decorView
        val preview = decor.findViewWithTag<ImageView>(HomeShortcutDialog.TAG_ICON_PREVIEW)
        assertNotNull("图标输入旁应有实时预览", preview)
        assertTrue(preview!!.layoutParams.width > 0)
        val extract = decor.findViewWithTag<View>(HomeShortcutDialog.TAG_EXTRACT)
        assertNotNull("应有从网页提取图标按钮", extract)
        assertTrue(extract!!.isClickable)
        ShadowToast.reset()
        extract.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("没有地址时应先提示填写网页", "请先填写有效的网页地址", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun mainMenuBookmarkDialogPrefillsAndAddsBookmarkAndHomeShortcut() {
        val dialog = BookmarkEditDialog.add(
            context = activity,
            initialTitle = "Example",
            initialUrl = "example.com",
            initialFolder = "默认"
        )
        val decor = dialog.window!!.decorView
        val title = decor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_TITLE)
        val url = decor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_URL)
        val icon = decor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_ICON)
        val folder = decor.findViewWithTag<EditText>(BookmarkEditDialog.TAG_FOLDER)
        val addHome = decor.findViewWithTag<CheckBox>(BookmarkEditDialog.TAG_ADD_HOME)
        assertNotNull("主菜单加书签应打开完整编辑器而不是直接入库", title)
        assertEquals("Example", title.text.toString())
        assertEquals("example.com", url.text.toString())
        assertNotNull("原版有图标地址输入框", icon)
        assertEquals("默认", folder.text.toString())
        assertNotNull("新增书签应有「添加到主页」勾选框", addHome)

        title.setText("示例站点")
        addHome.isChecked = true
        decor.findViewWithTag<View>(BookmarkEditDialog.TAG_CONFIRM).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse("确认后弹窗应关闭", dialog.isShowing)
        val saved = BookmarkStore.findByUrl("https://example.com")
        assertEquals("示例站点", saved?.title)
        val homes = HomeShortcutStore.all(context)
        assertEquals("勾选添加到主页后应多一个快捷方式", 1, homes.size)
        assertEquals(HomeShortcutType.DEFAULT, homes[0].type)
        assertEquals("https://example.com", homes[0].url)
        assertTrue("纯色兜底图标应是 color:// 格式", homes[0].icon.startsWith("color://"))
    }

    @Test
    fun savingSameUrlAgainUpdatesInsteadOfDuplicatingAndHomeStaysSingle() {
        fun add(title: String, checkHome: Boolean) {
            val dialog = BookmarkEditDialog.add(activity, title, "https://example.com")
            val decor = dialog.window!!.decorView
            decor.findViewWithTag<CheckBox>(BookmarkEditDialog.TAG_ADD_HOME).isChecked = checkHome
            decor.findViewWithTag<View>(BookmarkEditDialog.TAG_CONFIRM).performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
        add("第一版", true)
        add("更新后的标题", true)
        assertEquals("同 URL 不应出现两条书签", 1, BookmarkStore.items.size)
        assertEquals("更新后的标题", BookmarkStore.findByUrl("https://example.com")?.title)
        assertEquals("主页快捷方式也不应重复", 1, HomeShortcutStore.all(context).size)
    }

    @Test
    fun homeShortcutDialogIsSinglePageAndSupportsSeveralDefaults() {
        fun fillAndSave(name: String, url: String, icon: String) {
            val dialog = HomeShortcutDialog.show(activity)
            val decor = dialog.window!!.decorView
            decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_NAME).setText(name)
            decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_URL).setText(url)
            decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_ICON).setText(icon)
            decor.findViewWithTag<View>(HomeShortcutDialog.TAG_CONFIRM).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing)
        }
        fillAndSave("示例", "example.com", "#FF0000")
        fillAndSave("第二个", "https://two.example/path", "")
        val homes = HomeShortcutStore.all(context)
        assertEquals("不应再被旧的 MAX_CUSTOM=1 卡住", 2, homes.size)
        assertEquals("https://example.com", homes[0].url)
        assertEquals("color://FFFF0000", homes[0].icon)
        assertEquals("https://two.example/path", homes[1].url)
        assertEquals(HomeShortcutType.DEFAULT, homes[1].type)
        assertTrue(homes[1].icon.startsWith("color://"))
    }

    @Test
    fun shortcutDialogTypePickerCanSaveChinesePoetryShortcut() {
        val dialog = HomeShortcutDialog.show(activity)
        val decor = dialog.window!!.decorView
        val typeText = decor.findViewWithTag<TextView>(HomeShortcutDialog.TAG_TYPE)
        assertTrue(typeText.text.toString().contains("默认"))
        (typeText.parent as View).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val picker = ShadowDialog.getLatestDialog()
        assertTrue("显示样式应弹出居中列表", picker.isShowing)
        val poetry = findText(picker.window!!.decorView, "诗词")
        assertNotNull("原版样式选项要包含 默认/统计/诗词", poetry)
        poetry!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(typeText.text.toString().contains("诗词"))

        decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_NAME).setText("长风破浪会有时，直挂云帆济沧海")
        decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_URL).setText("李白")
        decor.findViewWithTag<View>(HomeShortcutDialog.TAG_CONFIRM).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val saved = HomeShortcutStore.all(context).single()
        assertEquals(HomeShortcutType.POETRY, saved.type)
        assertEquals("李白", saved.url)
    }

    @Test
    fun homeShortcutActionReportsDuplicateLikeOriginal() {
        assertEquals(
            HomeShortcutActions.Result.ADDED,
            HomeShortcutActions.addFromBookmark(context, "Example", "example.com")
        )
        assertEquals(
            HomeShortcutActions.Result.EXISTS,
            HomeShortcutActions.addFromBookmark(context, "Again", "https://example.com")
        )
        assertEquals("已经在主页啦！", HomeShortcutActions.message(HomeShortcutActions.Result.EXISTS))
        assertEquals(1, HomeShortcutStore.all(context).size)
    }

    @Test
    fun folderShortcutAddsOnceAndParsesBackToFolderPath() {
        assertEquals(
            HomeShortcutActions.Result.ADDED,
            HomeShortcutActions.addFromFolder(context, "技术", "技术/Android")
        )
        assertEquals(
            HomeShortcutActions.Result.EXISTS,
            HomeShortcutActions.addFromFolder(context, "技术", "技术/Android")
        )
        // 模拟重启：丢弃内存缓存，从刚刚写入的 JSON 重新解码。
        HomeShortcutStore.clearCacheForTests()
        val shortcut = HomeShortcutStore.all(context).single()
        assertEquals("技术/Android", HomeShortcutCodec.folderPath(shortcut.url))
        assertEquals("技术", shortcut.name)
    }

    /**
     * 首页本身：顶部圆网格放 4 个高频入口（书签/下载/历史/设置），
     * 自定义默认样式排在统计卡下方的 4 列网格里，统计/诗词样式是整行卡片。
     * 顺便出图 `home-shortcuts-multiple.png` 供人工核对。
     */
    @Test
    fun homeFragmentWrapsSeveralShortcutsInFourColumnsAndShowsExtraCards() {
        var list = HomeShortcutCodec.add(
            emptyList(), "一号", "https://one.example", "color://FF62A6FB", HomeShortcutType.DEFAULT
        )
        list = HomeShortcutCodec.add(
            list, "二号", "https://two.example", "star", HomeShortcutType.DEFAULT
        )
        list = HomeShortcutCodec.add(
            list, "三号", "https://three.example", "", HomeShortcutType.DEFAULT
        )
        list = HomeShortcutCodec.add(
            list, "长风破浪会有时，直挂云帆济沧海", "李白", "", HomeShortcutType.POETRY
        )
        list = HomeShortcutCodec.add(
            list, "统计", "", "", HomeShortcutType.DATA
        )
        list.forEach { assertTrue(HomeShortcutStore.add(context, it.name, it.url, it.icon, it.type)) }

        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val container = FrameLayout(host).apply { id = 0x1001 }
        host.setContentView(container)
        host.supportFragmentManager.beginTransaction()
            .add(0x1001, HomeFragment())
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val shortcuts = host.findViewById<LinearLayout>(R.id.shortcuts)
        // 顶部固定 4 个入口恰好一行；自定义项不再挤进这一行，也没有「添加」占位格。
        assertEquals(1, shortcuts.childCount)
        val fixedRow = shortcuts.getChildAt(0) as ViewGroup
        assertEquals(4, fixedRow.childCount)
        assertEquals(
            listOf("书签", "下载", "历史", "设置"),
            (0 until fixedRow.childCount).map { fixedRow.getChildAt(it).contentDescription?.toString() }
        )
        val expectedIconPx = host.resources.getDimensionPixelSize(R.dimen.home_shortcut_icon_size)
        val fixedIcon = (fixedRow.getChildAt(0) as ViewGroup).getChildAt(0) as ImageView
        assertEquals("固定入口图标应使用统一尺寸", expectedIconPx, fixedIcon.layoutParams.width)
        assertEquals("固定入口图标应使用统一尺寸", expectedIconPx, fixedIcon.layoutParams.height)
        // 自定义默认样式：统计卡下方的 4 列网格（3 格 + 1 个等宽占位）。
        val custom = host.findViewById<LinearLayout>(R.id.customShortcuts)
        assertEquals(View.VISIBLE, custom.visibility)
        assertEquals(1, custom.childCount)
        assertEquals(4, (custom.getChildAt(0) as ViewGroup).childCount)
        val customIcon = ((custom.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup)
            .getChildAt(0) as ImageView
        assertEquals("自定义快捷方式应与固定入口同尺寸", expectedIconPx, customIcon.layoutParams.width)
        assertEquals("自定义快捷方式应与固定入口同尺寸", expectedIconPx, customIcon.layoutParams.height)
        val extra = host.findViewById<ViewGroup>(R.id.extraShortcuts)
        assertEquals(View.VISIBLE, extra.visibility)
        assertEquals("诗词 + 统计两种样式各一张卡片", 2, extra.childCount)

        val root = host.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, 1080, 2340)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, "home-shortcuts-multiple.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    /** 仅用于本机预览：把两个原版形态的表单画到 `build/preview/`，便于人工核对再删。 */
    @Test
    fun renderDialogPreviews() {
        val bookmark = BookmarkEditDialog.add(activity, "嗅觉浏览器", "https://github.com/U707T/olfact")
        shot(bookmark.window!!.decorView, "dialog-bookmark-add.png")
        bookmark.dismiss()
        val shortcut = HomeShortcutDialog.show(activity)
        val decor = shortcut.window!!.decorView
        decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_NAME).setText("知乎")
        decor.findViewWithTag<EditText>(HomeShortcutDialog.TAG_URL).setText("https://www.zhihu.com")
        shot(decor, "dialog-shortcut-edit.png")
        shortcut.dismiss()
    }

    private fun shot(view: View, name: String) {
        val w = 1080
        val h = 2340
        val contentWidth = (w * 0.85f).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
        )
        view.layout(0, 0, contentWidth, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0x66000000)
        canvas.save()
        canvas.translate((w - contentWidth) / 2f, (h - view.measuredHeight) / 2f)
        view.draw(canvas)
        canvas.restore()
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(bitmap.width == w)
    }

    private fun findText(view: View, text: String): TextView? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findText(view.getChildAt(i), text)?.let { return it }
        }
        return null
    }
}

private fun Dialog.findViewWithTagRequired(tag: String): View = window!!.decorView.findViewWithTag(tag)
