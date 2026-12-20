package cn.olfact.app.ui.settings.pages

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import cn.olfact.app.data.RuntimeFlags
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * P1-1 第三个修复点：网站配置保存后，回浏览器必须按新配置重新应用。
 *
 * [SiteConfigsFragment.saveDraft] 之前写完 DataStore 就结束：当前页不会刷新，
 * 而 JS / 无图 / UA 这些项只在文档开始前生效，用户会觉得「保存了没生效」。
 * 现在保存成功会置 [RuntimeFlags.reloadPagesOnResume]，浏览器 `onResume` 里
 * 会 refreshConfig + reload（该消费点已有回归）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SiteConfigsSaveReloadTest {

    @Before
    fun setUp() {
        RuntimeFlags.reloadPagesOnResume = false
        idle()
    }

    @After
    fun tearDown() {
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

    /**
     * 保存协程里有一次真实 DataStore 写入（跑在 IO 线程）：
     * 轮询等标记出现，避免用固定 sleep 猜时间。
     */
    private fun awaitReloadFlag(timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (RuntimeFlags.reloadPagesOnResume) return true
            Thread.sleep(10)
        }
        return RuntimeFlags.reloadPagesOnResume
    }

    @Test
    fun `保存站点配置后标记返回浏览器重载`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val host = "p1-1-save-reload.example"
        val fragment = SiteConfigsFragment.newInstance(host)
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()

        val save = allViews(fragment.requireView()).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "保存" }
            ?: error("编辑态页头应有「保存」动作")
        assertTrue("保存前不应有返回重载标记", !RuntimeFlags.reloadPagesOnResume)

        save.performClick()

        assertTrue(
            "保存站点配置成功后必须标记回浏览器时刷新当前页（否则站点配置看起来没生效）",
            awaitReloadFlag()
        )
    }
}
