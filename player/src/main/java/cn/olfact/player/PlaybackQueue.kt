package cn.olfact.player

import java.io.Serializable

/**
 * 播放列表条目：播放器换片只需要这些字段（不含任何界面状态）。
 *
 * 刻意是 `Serializable` 而不是 Parcelable：player 模块不引入 appcompat/Android 依赖，
 * 纯 JVM 单测能直接构造；跨 Activity 传递走 `Intent.putExtra(EXTRA_QUEUE, queue)`。
 */
data class PlaybackQueueItem(
    val url: String,
    val title: String? = null,
    val kindWire: String = MediaKind.UNKNOWN.wireName,
    val mimeType: String? = null,
    val pageUrl: String? = null,
    val pageTitle: String? = null,
    val referer: String? = null,
    /** 播放/下载要透传的请求头（Cookie / Authorization / UA）。带 Cookie 的地址换片后仍要能播。 */
    val headers: Map<String, String> = emptyMap(),
    val isPrivate: Boolean = false,
    val live: Boolean = false,
    val userAgent: String? = null,
) : Serializable {

    /** 换成播放器入参；类型先按嗅探结果给的 wire 值，缺失时再按 URL/MIME 猜。 */
    fun toSource(): PlaybackSource {
        val declared = MediaKind.fromWire(kindWire)
        val kind = if (declared == MediaKind.UNKNOWN) MediaKind.detect(url, mimeType) else declared
        return PlaybackSource(
            url = url,
            kind = kind,
            title = title?.takeIf { it.isNotBlank() },
            pageUrl = pageUrl?.takeIf { it.isNotBlank() },
            pageTitle = pageTitle?.takeIf { it.isNotBlank() },
            mimeType = mimeType,
            headers = headers,
            referer = referer?.takeIf { it.isNotBlank() },
            isPrivate = isPrivate,
            live = live,
            userAgent = userAgent,
        )
    }

    /** 列表里显示用的标题：优先嗅探标题，其次 URL 末段。 */
    val displayTitle: String
        get() = title?.takeIf { it.isNotBlank() }
            ?: url.substringBefore('?').substringAfterLast('/').ifBlank { url }

    companion object {
        fun of(source: PlaybackSource): PlaybackQueueItem = PlaybackQueueItem(
            url = source.url,
            title = source.title,
            kindWire = source.kind.wireName,
            mimeType = source.mimeType,
            pageUrl = source.pageUrl,
            pageTitle = source.pageTitle,
            referer = source.referer,
            // 用 LinkedHashMap 保证 Serializable 可靠（`buildMap` 的实现类不保证可序列化）。
            headers = LinkedHashMap(source.headers),
            isPrivate = source.isPrivate,
            live = source.live,
            userAgent = source.userAgent,
        )
    }
}

/**
 * 播放列表（P0-4）：来源可以是「嗅探结果」或「收藏」，播放器与详情页共用同一套前进/后退语义。
 *
 * 纯数据 + 纯计算，只有 [items] / [index] 两个字段，拷贝后即可塞进 Intent：
 * ```kotlin
 * val next = queue.next(loop = false) ?: return   // null = 已经是最后一条
 * ```
 * 队列上限 [MAX_ITEMS]，避免 Intent 超过 Binder 事务大小上限。
 */
data class PlaybackQueue(
    val items: ArrayList<PlaybackQueueItem> = ArrayList(),
    val index: Int = 0,
) : Serializable {

    val size: Int get() = items.size

    val isEmpty: Boolean get() = items.isEmpty()

    val current: PlaybackQueueItem? get() = items.getOrNull(index)

    val hasNext: Boolean get() = nextIndex(loop = false) != null

    val hasPrevious: Boolean get() = previousIndex(loop = false) != null

    /** 「2/5」；只有一条或空队列时返回 null（界面据此隐藏序号）。 */
    val positionLabel: String?
        get() = if (size <= 1) null else "${(index + 1).coerceIn(1, size)}/$size"

    fun indexOf(url: String): Int = items.indexOfFirst { it.url == url }

    /** 下一条的下标；`loop=false` 到末尾返回 null（界面提示「已经是最后一条」）。 */
    fun nextIndex(loop: Boolean): Int? = when {
        isEmpty -> null
        index + 1 < size -> index + 1
        loop -> 0
        else -> null
    }

    fun previousIndex(loop: Boolean): Int? = when {
        isEmpty -> null
        index - 1 >= 0 -> index - 1
        loop -> size - 1
        else -> null
    }

    fun next(loop: Boolean): PlaybackQueue? = nextIndex(loop)?.let { select(it) }

    fun previous(loop: Boolean): PlaybackQueue? = previousIndex(loop)?.let { select(it) }

    /** 选中某一条；下标非法返回 null（调用方据此不做任何切换）。 */
    fun select(target: Int): PlaybackQueue? {
        if (target !in items.indices) return null
        return copy(index = target)
    }

    /** 把当前条目换成一个新的播放源（例如补到了更完整的标题/MIME）。 */
    fun replaceCurrent(item: PlaybackQueueItem): PlaybackQueue {
        if (index !in items.indices) return this
        val next = ArrayList(items)
        next[index] = item
        return copy(items = next)
    }

    companion object {
        /** 队列上限：Intent 里放 100 条 URL + 标题远低于 Binder 1MB 限制。 */
        const val MAX_ITEMS = 100

        val EMPTY = PlaybackQueue()

        /**
         * 构造队列并把 [currentUrl] 定位成当前项；URL 不在列表里时 [currentUrl] 追加到末尾，
         * 保证「从收藏/最近嗅探进入」也有前后可切。
         */
        fun of(
            items: List<PlaybackQueueItem>,
            currentUrl: String? = null,
            maxItems: Int = MAX_ITEMS,
        ): PlaybackQueue {
            val builder = ArrayList<PlaybackQueueItem>(maxItems.coerceIn(1, MAX_ITEMS))
            items.asSequence()
                .filter { it.url.isNotBlank() }
                .forEach { item ->
                    if (builder.size < maxItems.coerceIn(1, MAX_ITEMS) &&
                        builder.none { it.url == item.url }
                    ) {
                        builder.add(item)
                    }
                }
            val url = currentUrl?.takeIf { it.isNotBlank() }
            if (url != null && builder.none { it.url == url }) {
                if (builder.size >= maxItems.coerceIn(1, MAX_ITEMS)) builder.removeAt(builder.lastIndex)
                builder.add(items.firstOrNull { it.url == url } ?: PlaybackQueueItem(url = url))
            }
            val index = url?.let { target -> builder.indexOfFirst { it.url == target } } ?: -1
            return PlaybackQueue(
                items = builder,
                index = if (index >= 0) index else 0,
            )
        }
    }
}

/**
 * 「选集/列表」弹层的纯逻辑（M-P1）：给队列打标签、决定点哪一条才真的换集。
 *
 * 界面只负责显示与调用。把「点当前条不重建播放器」「队列只有一条不换」「下标越界」这些判断
 * 收在这里，播放页控制条与原详情页的「列表」入口共用同一套语义，也便于 JVM 单测。
 */
object QueuePicker {

    /** 弹层每一行的文案：「▶ 2. 第 2 集」；当前条目带播放箭头。 */
    fun labels(queue: PlaybackQueue?): List<String> {
        if (queue == null || queue.isEmpty) return emptyList()
        return queue.items.mapIndexed { index, item ->
            val prefix = if (index == queue.index) "▶ " else ""
            "$prefix${index + 1}. ${item.displayTitle}"
        }
    }

    /**
     * 点了第 [target] 条要切到哪个队列。
     *
     * @return null = 不需要换集（点的是当前条 / 队列为空或只有一条 / 下标非法），
     *        调用方据此保持播放器不动，不能当成失败重开播放。
     */
    fun select(queue: PlaybackQueue?, target: Int): PlaybackQueue? {
        if (queue == null || queue.size <= 1) return null
        if (target !in queue.items.indices) return null
        if (target == queue.index) return null
        return queue.select(target)
    }
}
