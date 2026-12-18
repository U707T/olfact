package cn.olfact.app.data

import cn.olfact.ai.ProviderStore
import cn.olfact.ai.crypto.InMemorySecretBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AiAdapterSelectionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `active id reports the effective provider when legacy selection is disabled`() {
        val file = File(temporary.root, "legacy-providers.json")
        file.writeText(
            """
            {"selectedId":"openai","providers":[
              {"id":"openai","name":"OpenAI","baseUrl":"https://api.openai.com/v1","model":"gpt-4o-mini",
               "keyRef":"k1","temperature":0.7,"maxTokens":4096,"topP":1.0,"enabled":false},
              {"id":"deepseek","name":"DeepSeek","baseUrl":"https://api.deepseek.com/v1","model":"deepseek-chat",
               "keyRef":"k2","temperature":0.7,"maxTokens":4096,"topP":1.0,"enabled":true}
            ]}
            """.trimIndent()
        )
        val adapter = AiAdapter(ProviderStore(file, InMemorySecretBox()))
        assertEquals("deepseek", adapter.activeId())
        assertTrue(adapter.all().first { it.id == "deepseek" }.enabled)
        assertFalse(adapter.all().first { it.id == "openai" }.enabled)
    }

    @Test
    fun `disabling the current provider moves the adapter current to an enabled one`() {
        val adapter = AiAdapter(
            ProviderStore(File(temporary.root, "providers.json"), InMemorySecretBox())
        )
        adapter.setActive("deepseek")
        assertEquals("deepseek", adapter.activeId())
        adapter.setEnabled("deepseek", false)
        assertEquals("openai", adapter.activeId())
    }
}
