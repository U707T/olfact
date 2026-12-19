package cn.olfact.app.ui.ai

import android.text.InputType
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import cn.olfact.ai.ProviderStore
import cn.olfact.ai.crypto.InMemorySecretBox
import cn.olfact.app.MainActivity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.settings.pages.AiFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File

/**
 * 供应商快速配置闭环（Robolectric 没有 AndroidKeyStore，所以用临时 [ProviderStore] +
 * [InMemorySecretBox] 注入；生产仍写 [cn.olfact.ai.AiFacade] 的本机 Keystore 存储）。
 *
 * 覆盖：
 * - 新装预置供应商（OpenAI/DeepSeek）缺 Key 时，[AiActions.prepare] 直接弹密码输入框而不是只让去设置；
 * - 空 Key 被拦下、保存成功写入同一存储并调用 onReady 继续原动作；
 * - 远端供应商新增时必须填 Key，本地 Ollama 可留空；
 * - 「管理供应商」仍能进入 AI 设置页。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class AiQuickConfigTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
    }

    @After
    fun tearDown() {
        runCatching {
            ShadowDialog.getShownDialogs().forEach { if (it.isShowing) it.dismiss() }
        }
        AppSettings.reset()
    }

    private fun newActivity(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idleMain()
        activity.supportFragmentManager.executePendingTransactions()
        idleMain()
        return activity
    }

    private fun store(name: String = "providers.json"): ProviderStore =
        ProviderStore(File(temporary.root, name), InMemorySecretBox())

    private fun emptyStore(name: String = "empty-providers.json"): ProviderStore {
        val file = File(temporary.root, name)
        file.writeText("""{"selectedId":null,"providers":[]}""")
        return ProviderStore(file, InMemorySecretBox())
    }

    private fun latestDialog(): AlertDialog = ShadowDialog.getLatestDialog() as AlertDialog

    @Test
    fun preparePromptsMissingKeyThenSavesAndContinues() {
        val activity = newActivity()
        val store = store()
        // 新装 ProviderStore 默认有预置供应商但没有 Key。
        val provider = store.selected()
        assertNotNull(provider)
        assertNull("预置供应商默认没有 Key", store.apiKey(provider!!))

        var readyCalls = 0
        val ready = AiActions.prepare(activity, onReady = { readyCalls++ }, providers = store)
        assertNull("缺 Key 时 prepare 返回 null 并弹快速配置框", ready)
        idleMain()

        val dialog = latestDialog()
        assertTrue("缺 Key 应直接弹出补 Key 对话框", dialog.isShowing)
        val root = dialog.window!!.decorView
        val texts = allTexts(root)
        assertTrue("对话框标题应为填写 API Key：$texts", texts.contains("填写 API Key"))
        assertTrue("说明应指出 Key 属于哪个供应商：$texts", texts.any { it.contains("OpenAI") })
        val input = findEdit(root, "API Key")
        assertTrue(
            "Key 输入框应为密码样式",
            input.inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD != 0,
        )

        // 空 Key 保存：不关闭、不写存储、不调用 onReady。
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idleMain()
        assertEquals(0, readyCalls)
        assertTrue("空 Key 保存后应留在对话框", dialog.isShowing)
        assertEquals("请填写 API Key", ShadowToast.getTextOfLatestToast())
        assertNull(store.apiKey(store.selected()!!))

        // 填入 Key 保存：写入同一 ProviderStore / SecretBox，关闭对话框并继续原动作。
        input.setText("sk-test-key")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idleMain()
        assertEquals("保存成功后应执行 onReady 继续原动作", 1, readyCalls)
        assertFalse("保存成功后应关闭对话框", dialog.isShowing)
        assertEquals("sk-test-key", store.apiKey(store.selected()!!))

        // 同一存储再次 prepare 应直接 Ready（不会又被缺 Key 挡住）。
        val readyAgain = AiActions.prepare(activity, providers = store)
        assertNotNull("保存 Key 后应可直接使用", readyAgain)
        assertEquals("openai", readyAgain!!.provider.id)
        assertEquals("sk-test-key", readyAgain.apiKey)
    }

    @Test
    fun addRemoteProviderRequiresApiKeyThenSavesAndContinues() {
        val activity = newActivity()
        val store = emptyStore()
        assertNull("空存储没有可选供应商", store.selected())

        var savedCalls = 0
        // 没有供应商 → prepare（以及空态按钮）走 promptAddProvider；默认预置是远端 DeepSeek。
        val ready = AiActions.prepare(activity, onReady = { savedCalls++ }, providers = store)
        assertNull(ready)
        idleMain()

        val dialog = latestDialog()
        assertTrue(dialog.isShowing)
        val root = dialog.window!!.decorView
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idleMain()

        assertEquals("远端空 Key 不应保存", 0, savedCalls)
        assertTrue("空 Key 保存后应留在对话框里补 Key", dialog.isShowing)
        assertTrue("不应写入任何供应商", store.list().isEmpty())
        assertTrue(
            "应提示远端供应商需要 API Key：${ShadowToast.getTextOfLatestToast()}",
            ShadowToast.getTextOfLatestToast().contains("需要 API Key"),
        )

        findEdit(root, "API Key").setText("sk-deepseek")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idleMain()
        assertEquals(1, savedCalls)
        assertFalse(dialog.isShowing)
        val saved = store.selected()
        assertNotNull(saved)
        assertEquals("DeepSeek", saved!!.name)
        assertEquals("sk-deepseek", store.apiKey(saved))

        val readyAgain = AiActions.prepare(activity, providers = store)
        assertNotNull("远端供应商带 Key 保存后应可直接使用", readyAgain)
        assertEquals("sk-deepseek", readyAgain!!.apiKey)
    }

    @Test
    fun addLocalOllamaProviderAllowsBlankKey() {
        val activity = newActivity()
        val store = emptyStore()
        var savedCalls = 0
        AiActions.prepare(activity, onReady = { savedCalls++ }, providers = store)
        idleMain()

        val dialog = latestDialog()
        val root = dialog.window!!.decorView
        // 点预置 chip 切到本机 Ollama（127.0.0.1），Key 留空。
        findText(root, "本地 Ollama")!!.performClick()
        idleMain()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idleMain()

        assertEquals("本机 Ollama 可留空 Key 保存", 1, savedCalls)
        assertFalse(dialog.isShowing)
        val saved = store.selected()
        assertNotNull(saved)
        assertEquals("本地 Ollama", saved!!.name)
        assertFalse(saved.requiresApiKey())
        assertNull(store.apiKey(saved))

        val ready = AiActions.prepare(activity, providers = store)
        assertNotNull("本机 Ollama 不要求 Key，应直接 Ready", ready)
        assertEquals("本地 Ollama", ready!!.provider.name)
    }

    @Test
    fun missingKeyDialogCanOpenProviderManagement() {
        val activity = newActivity()
        val store = store()
        AiActions.promptApiKey(activity, store.selected()!!, providers = store)
        idleMain()
        val dialog = latestDialog()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        idleMain()
        assertFalse(dialog.isShowing)
        activity.supportFragmentManager.executePendingTransactions()
        idleMain()
        assertTrue("「管理供应商」应进入 AI 设置页", Nav.current() is AiFragment)
    }
}
