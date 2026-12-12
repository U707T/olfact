package cn.olfact.app.data

/**
 * 「按时间从新到旧」列表的插回位置，用于撤销删除。
 *
 * 历史与收藏都按时间倒序展示：历史还按「今天 / 昨天 / 更早」分组，收藏的新条目也插在最前面。
 * 撤销时直接 `add(0, item)` 会把一条上周的记录塞进「今天」分组、或让旧收藏跳到列表顶部，
 * 因此按时间戳二分找位置。列表假定已按 [timestamp] 降序（与 `record()` / `importAll()` 一致）。
 *
 * 相同时间戳插在已有同值项之后，保持「先来的在前」。
 */
internal fun <T> newestFirstInsertIndex(items: List<T>, timestamp: (T) -> Long, value: Long): Int {
    var low = 0
    var high = items.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (timestamp(items[mid]) >= value) low = mid + 1 else high = mid
    }
    return low
}
