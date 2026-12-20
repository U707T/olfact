package cn.olfact.player

import android.app.Activity

/**
 * app 壳注入给播放页的「外挂动作」。
 *
 * 依赖方向固定 `app → player`：播放页不能反向 import `app/ui/cast/CastDialog` 或 app 的设置仓库，
 * 所以由 app 在启动时注册一份实现（见 `cn.olfact.app.ui.player.PlayerHostBridge`）。
 * 未注册时播放页的入口照常显示，点了给「尚未就绪」提示——既不崩溃，也不做假成功。
 */
interface PlayerHostActions {

    /**
     * 打开投屏界面（app 侧复用已有的 DLNA `CastDialog`：SsdpDiscovery + AVTransport）。
     *
     * @return true = 已打开投屏界面；false = 当前环境没有可用的投屏实现（调用方据此提示）。
     */
    fun openCast(activity: Activity, source: PlaybackSource): Boolean

    /**
     * 记住用户选的画面比例（写 `player.aspect` 设置，下次起播/设置页同步）。
     * 不实现时播放页只在本次会话内生效。
     */
    fun rememberAspect(aspectKey: String) {}
}

/**
 * 注册表：app 在 `ModuleBackends.install()` 里赋值，播放页只读。
 * `@Volatile` 是因为注册发生在 Application.onCreate 后台线程之前/期间，而播放页在主线程读。
 */
object PlayerHost {
    @Volatile
    var actions: PlayerHostActions? = null
}
