package cn.olfact.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.olfact.web.doh.DnsRules
import cn.olfact.web.doh.DohMode
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 出厂默认：DoH 与 Linux.do 加速开启，linux.do / hb.unsnow.org / hb.lafi.sh 默认走 DoH。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DohDefaultsTest {

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext<Context>())
        AppSettings.reset()
    }

    @After
    fun tearDown() {
        AppSettings.reset()
    }

    @Test
    fun dohAndLinuxAccelerationAreOnByDefault() {
        assertTrue("DoH 必须默认开启", AppSettings.get(K.DOH_ENABLED))
        assertTrue("Linux.do 原生加速必须默认开启", AppSettings.get(K.DOH_LINUX_ACCEL))
    }

    @Test
    fun requiredHostsAreCoveredByDefaultRulesInEveryMode() {
        val parsed = DnsRules.parse(AppSettings.get(K.DOH_RULES), DohMode.SMART)
        for (mode in listOf(DohMode.SMART, DohMode.ONLY_LISTED, DohMode.EXCLUDE_LISTED)) {
            val rules = parsed.withMode(mode)
            for (host in listOf(
                "linux.do", "cdn.linux.do",
                "hb.unsnow.org", "sub.hb.unsnow.org",
                "hb.lafi.sh", "sub.hb.lafi.sh"
            )) {
                assertTrue("$mode 下 $host 应默认走 DoH", rules.useDoh(host))
            }
        }
    }
}
