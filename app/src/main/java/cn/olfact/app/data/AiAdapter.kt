package cn.olfact.app.data

import cn.olfact.core.api.AiProvider
import cn.olfact.core.api.ProviderStore
import kotlinx.coroutines.flow.map

/** `core/api` AI 面板 → B3 的 `ProviderStore`（密钥仍走 Keystore）。 */
class AiAdapter(private val store: cn.olfact.ai.ProviderStore) : ProviderStore {

    override fun all(): List<AiProvider> = store.list().map { p ->
        AiProvider(
            id = p.id,
            name = p.name,
            baseUrl = p.baseUrl,
            // 列表不带明文 key（之前逐个 Keystore 解密塞进每个对象，备份导出也会顺手带出去）
            apiKey = "",
            model = p.model,
            enabled = p.enabled,
            maxTokens = p.maxTokens
        )
    }

    override fun apiKey(id: String): String? = store.get(id)?.let { store.apiKey(it) }

    override fun save(provider: AiProvider) {
        val existing = store.get(provider.id)
        store.upsert(
            (existing ?: cn.olfact.ai.AiProvider(
                id = provider.id, name = provider.name, baseUrl = provider.baseUrl, model = provider.model
            )).copy(
                name = provider.name,
                baseUrl = provider.baseUrl,
                model = provider.model,
                enabled = provider.enabled,
                // 0 表示面板没给值（旧数据/未编辑），保留已保存的上限。
                maxTokens = provider.maxTokens.takeIf { it > 0 } ?: existing?.maxTokens ?: DEFAULT_MAX_TOKENS
            ),
            apiKey = provider.apiKey.ifBlank { null }
        )
    }

    override fun remove(id: String) = store.remove(id)

    override fun setEnabled(id: String, enabled: Boolean) {
        val p = store.get(id) ?: return
        store.upsert(p.copy(enabled = enabled))
    }

    // 实际生效的当前项：旧数据里 selectedId 可能指向禁用项，selected() 会回退到首个启用项。
    override fun activeId(): String? = store.selected()?.id

    override fun setActive(id: String?) {
        if (id == null) return
        store.select(id)
    }

    private companion object {
        /** 与 AI 模块的 AiProvider 默认值一致；面板没给值时兜底。 */
        const val DEFAULT_MAX_TOKENS = 4096
    }
}
