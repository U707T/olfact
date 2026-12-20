package cn.olfact.app.ui.player

import android.app.Activity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.ui.cast.CastDialog
import cn.olfact.player.PlayerHost
import cn.olfact.player.PlayerHostActions
import cn.olfact.player.PlaybackSource

/**
 * 内置播放页控制条「更多」里两个必须由 app 壳提供的动作（M-P1）。
 *
 * 依赖方向固定 `app → player`：`player` 模块看不到 `app/ui/cast/CastDialog` 与 app 的设置仓库，
 * 所以播放页只声明 [PlayerHostActions] 接口，由这里实现并在
 * [cn.olfact.app.data.ModuleBackends.install] 里注册（轻量对象，不读盘，同步注册即可）。
 *
 * 不复制播放页详情卡片的逻辑：DLNA 投屏直接调同一个 [CastDialog]，
 * 画面比例写回同一个 `K.PLAYER_ASPECT`，两处入口永远同一套行为。
 */
internal object PlayerHostBridge : PlayerHostActions {

    /** 由 [cn.olfact.app.data.ModuleBackends] 调用；重复调用无副作用。 */
    fun install() {
        PlayerHost.actions = this
    }

    override fun openCast(activity: Activity, source: PlaybackSource): Boolean {
        CastDialog.show(
            activity,
            mediaUrl = source.url,
            title = source.title?.takeIf { it.isNotBlank() }
                ?: source.pageTitle?.takeIf { it.isNotBlank() },
            mimeType = source.resolvedMimeType() ?: source.mimeType
        )
        return true
    }

    override fun rememberAspect(aspectKey: String) {
        // 与设置页「播放 → 画面比例」是同一个键，改完两处一致；下次起播按新值渲染。
        AppSettings.set(K.PLAYER_ASPECT, aspectKey)
    }
}
