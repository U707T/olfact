package cn.olfact.core.adblock

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * `subscriptions.json` 版本迁移（v1 → v2）：
 * 旧安装里 EasyList China 是 enabled=false（旧默认），新建索引用不了默认值，必须迁移一次；
 * 迁移后落盘 version=2，用户之后再关闭不会被复活。
 */
class SubscriptionStoreMigrationTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-sub-migration").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun indexFile() = File(dir, "subscriptions.json")

    private fun writeLegacy(itemsJson: String) {
        // 旧版 StoreFile(version = 1) + encodeDefaults=true 的实际落盘形态（显式带 version=1）。
        indexFile().writeText(
            """
            {
                "version": 1,
                "items": [
                    $itemsJson
                ]
            }
            """.trimIndent()
        )
    }

    private fun versionOnDisk(): Int =
        Json.parseToJsonElement(indexFile().readText()).jsonObject["version"]!!.jsonPrimitive.int

    private fun easylist(id: String = "easylist-china", enabled: Boolean) = """
        {
            "id": "$id",
            "title": "EasyList China",
            "url": "https://easylist-downloads.adblockplus.org/easylistchina.txt",
            "enabled": $enabled,
            "order": 2
        }
    """.trimIndent()

    @Test
    fun `旧版 v1 的 EasyList China 一次性启用并落盘 version 2`() {
        writeLegacy(
            """
            {
                "id": "easylist-china",
                "title": "EasyList China",
                "url": "https://easylist-downloads.adblockplus.org/easylistchina.txt",
                "enabled": false,
                "builtinAsset": null,
                "lastUpdated": 123,
                "etag": "\"old\"",
                "lastModified": null,
                "ruleCount": 5,
                "lastError": null,
                "order": 2
            },
            {
                "id": "adguard-cn",
                "title": "AdGuard 中文过滤器",
                "url": "https://filters.adtidy.org/extension/ublock/filters/224.txt",
                "enabled": false,
                "order": 3
            },
            {
                "id": "custom-keep",
                "title": "自定义",
                "url": "https://a.test/list.txt",
                "enabled": true,
                "order": 100,
                "ruleCount": 9
            }
            """.trimIndent()
        )

        val store = SubscriptionStore(dir)
        val easy = store.items.value.first { it.id == "easylist-china" }
        assertTrue("旧安装升级后 EasyList China 应默认启用", easy.enabled)
        // copy(enabled=true) 不能丢掉其它字段
        assertEquals(123L, easy.lastUpdated)
        assertEquals(5, easy.ruleCount)
        assertEquals("\"old\"", easy.etag)

        assertFalse("迁移只针对 EasyList China，其它订阅保持原状", store.items.value.first { it.id == "adguard-cn" }.enabled)
        val custom = store.items.value.first { it.id == "custom-keep" }
        assertTrue(custom.enabled)
        assertEquals(9, custom.ruleCount)

        assertEquals("迁移后索引版本必须提升", 2, versionOnDisk())
        // 再加载一次（模拟下次启动）：不再触发迁移，也不重复写坏数据
        val again = SubscriptionStore(dir)
        assertTrue(again.items.value.first { it.id == "easylist-china" }.enabled)
        assertEquals(2, versionOnDisk())
    }

    @Test
    fun `全新安装默认启用 EasyList China 且索引写成 version 2`() {
        assertFalse(indexFile().exists())
        val store = SubscriptionStore(dir)

        val easy = store.items.value.firstOrNull { it.id == "easylist-china" }
        assertNotNull(easy)
        assertTrue("新建索引直接使用订阅目录里的 enabled=true", easy!!.enabled)
        assertTrue("全新安装不应靠迁移才启用", SubscriptionCatalog.builtins().first { it.id == "easylist-china" }.enabled)
        assertTrue(indexFile().isFile)
        assertEquals(2, versionOnDisk())
        assertEquals(2, SubscriptionStore.CURRENT_VERSION)

        // 再次加载保持默认启用
        assertTrue(SubscriptionStore(dir).items.value.first { it.id == "easylist-china" }.enabled)
    }

    @Test
    fun `迁移后用户再次关闭 EasyList China 不会被下一次加载复活`() {
        writeLegacy(easylist(enabled = false))
        val store = SubscriptionStore(dir)
        assertTrue(store.items.value.first { it.id == "easylist-china" }.enabled)

        val updated = store.update("easylist-china") { it.copy(enabled = false) }
        assertNotNull(updated)
        assertFalse(updated!!.enabled)
        assertEquals("用户关闭后落盘仍应是 v2（不能回退成 v1 再触发迁移）", 2, versionOnDisk())

        val reloaded = SubscriptionStore(dir)
        val easy = reloaded.items.value.first { it.id == "easylist-china" }
        assertFalse("迁移只发生一次，用户后续关闭必须保持关闭", easy.enabled)
        assertEquals(2, versionOnDisk())
        // 再加载一次仍然关闭
        assertFalse(SubscriptionStore(dir).items.value.first { it.id == "easylist-china" }.enabled)
    }

    @Test
    fun `当前版本里关闭的 EasyList China 不迁移（版本门控而非按 id 门控）`() {
        indexFile().writeText(
            """
            {
                "version": 2,
                "items": [
                    ${easylist(enabled = false)}
                ]
            }
            """.trimIndent()
        )
        val store = SubscriptionStore(dir)
        assertFalse("version=2 的用户关闭状态必须尊重", store.items.value.first { it.id == "easylist-china" }.enabled)
        assertFalse(SubscriptionStore(dir).items.value.first { it.id == "easylist-china" }.enabled)
    }

    @Test
    fun `旧版里已删除 EasyList China 时迁移不会把它加回来`() {
        writeLegacy(
            """
            {
                "id": "custom-only",
                "title": "自定义",
                "url": "https://a.test/list.txt",
                "enabled": true,
                "order": 100
            }
            """.trimIndent()
        )
        val store = SubscriptionStore(dir)
        assertEquals(listOf("custom-only"), store.items.value.map { it.id })
        assertNull(store.items.value.firstOrNull { it.id == "easylist-china" })
        assertEquals("没有可迁移项也要把版本升到 2，避免以后反复进入迁移分支", 2, versionOnDisk())
    }

    @Test
    fun `旧版里 EasyList China 本来就启用时保持启用且不重复规则`() {
        writeLegacy(easylist(enabled = true))
        val store = SubscriptionStore(dir)
        assertEquals(1, store.items.value.count { it.id == "easylist-china" })
        assertTrue(store.items.value.first { it.id == "easylist-china" }.enabled)
        assertEquals(2, versionOnDisk())
    }
}
