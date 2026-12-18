package cn.olfact.app.data

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingReloadTest {
    @Test
    fun `pending reload flag is set and cleared explicitly`() {
        val context = Context()
        assertFalse(PendingReload.isPending(context))
        PendingReload.mark(context)
        assertTrue(PendingReload.isPending(context))
        PendingReload.clear(context)
        assertFalse(PendingReload.isPending(context))
    }
}
