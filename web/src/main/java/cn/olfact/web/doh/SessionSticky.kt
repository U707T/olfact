package cn.olfact.web.doh

/**
 * 会话粘性（TECH-PLAN §4.5-7）。
 *
 * 某标签页主域命中 DoH 规则后，该页发起的所有 host 都走 DoH，
 * 这样第三方子资源（CDN、统计、字体）也一起加密，拦截率从 ~60% 提到 ~90%。
 */
class SessionSticky(
    private val ttlMs: Long = 10 * 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    /**
     * 一个标签页当前文档的粘性登记。
     *
     * [hosts] 只包含这个文档主域和它实际 touch 过的 host；按文档而不是按 host 保存，
     * 关闭标签或主框架导航时才能把整份登记一并撤掉。每个 host 各自带过期时间。
     */
    private class DocumentSticky(val hosts: MutableMap<String, Long>)

    private val lock = Any()
    private val documents = HashMap<String, DocumentSticky>()

    /** 主文档加载时调用。useDoh 为该主域是否已经决定走 DoH。 */
    fun onMainFrame(tabId: String, host: String, useDoh: Boolean) {
        val h = host.normalizeHost()
        synchronized(lock) {
            // 旧的粘性属于旧文档：连同它登记过的第三方 host 一起移除。
            documents.remove(tabId)
            if (h.isEmpty() || !useDoh) return
            documents[tabId] = DocumentSticky(hashMapOf(h to clock() + ttlMs))
        }
    }

    /** 页内任意子资源请求时调用；只有该标签页已经进入粘性模式才记录。 */
    fun touch(tabId: String, host: String) {
        val h = host.normalizeHost()
        if (h.isEmpty()) return
        synchronized(lock) {
            val document = documents[tabId] ?: return
            document.hosts[h] = clock() + ttlMs
        }
    }

    /**
     * 任意仍存活的文档登记过 [host]（或它的父域）即返回 true。
     *
     * DNS 层拿不到发起请求的标签 id，因此这里查询的是所有活动文档的并集；
     * 关闭标签、主框架导航和规则切换会撤掉对应登记，过期条目也不再参与匹配。
     */
    fun isStickyHost(host: String): Boolean {
        val h = host.normalizeHost()
        if (h.isEmpty()) return false
        synchronized(lock) {
            val now = clock()
            pruneLocked(now)
            if (documents.isEmpty()) return false
            var candidate = h
            while (true) {
                for (document in documents.values) {
                    val expiresAt = document.hosts[candidate]
                    if (expiresAt != null && expiresAt > now) return true
                }
                val dot = candidate.indexOf('.')
                if (dot < 0) break
                candidate = candidate.substring(dot + 1)
            }
            return false
        }
    }

    fun closeTab(tabId: String) = synchronized(lock) {
        // 移除该标签的全部 host，而不是只停止以后登记；否则旧第三方 host 会一直粘到 TTL。
        documents.remove(tabId)
        Unit
    }

    fun reset() = synchronized(lock) {
        documents.clear()
        Unit
    }

    fun hostCount(): Int = synchronized(lock) {
        val now = clock()
        pruneLocked(now)
        val hosts = HashSet<String>()
        for (document in documents.values) {
            for ((host, expiresAt) in document.hosts) {
                if (expiresAt > now) hosts.add(host)
            }
        }
        hosts.size
    }

    /** 只清理过期 host；文档本身保留到导航/关闭/规则切换，页面内后续 touch 仍可刷新登记。 */
    private fun pruneLocked(now: Long) {
        for (document in documents.values) {
            val iterator = document.hosts.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value <= now) iterator.remove()
            }
        }
    }
}
