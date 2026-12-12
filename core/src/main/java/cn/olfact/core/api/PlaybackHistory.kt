package cn.olfact.core.api

/**
 * 「清除播放记录/续播断点」契约。
 *
 * player 模块不能反向依赖 app（依赖方向固定 `app → player → core`），所以退出清数据、
 * 设置页清理通过 `OlfactServices.playbackHistory` 调用这个接口；实现放在 player 的
 * `PlayerPrefs`，app 在模块装配时注册。
 */
fun interface PlaybackHistoryCleaner {
    /** 清除全部续播断点，返回删除条数；不修改倍速等播放设置。 */
    fun clearPlaybackHistory(): Int
}
