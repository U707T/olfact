package cn.olfact.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryImportCountTest {
    @Test
    fun countsOnlyDistinctNewUrlsRemainingAfterTrim() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val limit = AppSettings.get(K.HISTORY_LIMIT)
        try {
            AppSettings.set(K.HISTORY_LIMIT, "2")
            HistoryStore.clearNow(ctx)
            val local = HistoryEntry("local", "https://example.org/local", 2L)
            val fresh = HistoryEntry("fresh", "https://example.org/fresh", 3L)
            val old = HistoryEntry("old", "https://example.org/old", 1L)
            HistoryStore.importAll(ctx, listOf(local))
            val batch = listOf(local, fresh, fresh, old)
            assertEquals(1, HistoryStore.importAll(ctx, batch))
            assertEquals(listOf(fresh, local), HistoryStore.items)
            assertEquals(0, HistoryStore.importAll(ctx, batch))
        } finally {
            AppSettings.set(K.HISTORY_LIMIT, limit)
            HistoryStore.clearNow(ctx)
        }
    }
}
