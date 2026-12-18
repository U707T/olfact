package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.settings.SettingsSurface
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.SettingItem
import cn.olfact.player.external.FallbackPlayer

/**
 * 选择播放器：内置 / 已安装的外部播放器。
 *
 * 写 [K.PLAYER_BACKEND]（builtin / external）与 [K.PLAYER_EXTERNAL]（外部包名），
 * C 组起播时按这两个键委派；外部播放器起不来时 C 组用 `FallbackPlayer` 回退内置，
 * 所以这里不提供「只用外部、失败即报错」的选项。
 */
class PlayerChooserFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "选择播放器"
        b.header.onBack = { Nav.pop() }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        b.content.addView(sectionTitle("内置播放器"))
        b.content.addView(settingGroup(
            choice(
                title = "内置播放器（推荐）",
                summary = "支持片头片尾、倍速、定时停止、画中画与手势",
                backend = BACKEND_BUILTIN,
                pkg = ""
            )
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("外部播放器"))
        val targets = FallbackPlayer.availableTargets(ctx)
        val group = SettingGroup(ctx)
        // 这一档不需要包名：起播时交给系统 chooser，因此在 Android 11+ 看不到应用列表时也能用。
        group.addRow(
            choice(
                title = "由系统选择（每次弹出应用列表）",
                summary = "不固定某个播放器；适合装了多个播放器轮换使用",
                backend = BACKEND_EXTERNAL,
                pkg = ""
            )
        )
        targets.forEach { target ->
            group.addRow(
                choice(
                    title = target.label,
                    summary = target.packageName,
                    backend = BACKEND_EXTERNAL,
                    pkg = target.packageName
                )
            )
        }
        b.content.addView(group)
        cardBottomMargin(group)
        if (targets.isEmpty()) {
            b.content.addView(note(
                "没列出具体播放器：Android 11 起应用列表受包可见性限制（需要 manifest 的 <queries> 声明）。" +
                    "先用「由系统选择」也能起播；外部播放器失败时自动回退内置播放器。"
            ))
        }

        b.content.addView(sectionTitle("当前选择"))
        b.content.addView(settingGroup(
            setting("播放器", SettingsSurface.playerBackendLabel(AppSettings.get(K.PLAYER_BACKEND))),
            setting(
                "外部播放器",
                AppSettings.get(K.PLAYER_EXTERNAL).ifBlank { "由系统选择" }
            ),
            setting("恢复内置播放器") {
                AppSettings.set(K.PLAYER_BACKEND, BACKEND_BUILTIN)
                AppSettings.set(K.PLAYER_EXTERNAL, "")
                Nav.toast("已恢复内置播放器")
                render()
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "内置播放器支持嗅探结果连播、片头片尾跳转与定时停止；外部播放器只负责起播，" +
                "这些能力由外部应用自己决定。"
        ))
    }

    /** 单选行：勾选即写入两个键，再整页重画以同步勾选态。 */
    private fun choice(title: String, summary: String?, backend: String, pkg: String): SettingItem =
        SettingItem(requireContext()).apply {
            this.title = title
            this.summary = summary
            mode = SettingItem.Mode.CHECKBOX
            isCheckedItem = AppSettings.get(K.PLAYER_BACKEND) == backend &&
                (backend != BACKEND_EXTERNAL || AppSettings.get(K.PLAYER_EXTERNAL) == pkg)
            onCheckedChange = {
                AppSettings.set(K.PLAYER_BACKEND, backend)
                AppSettings.set(K.PLAYER_EXTERNAL, pkg)
                render()
                Nav.toast(if (backend == BACKEND_EXTERNAL) "已改为外部播放器：$title" else "已改为内置播放器")
            }
        }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val BACKEND_BUILTIN = "builtin"
        private const val BACKEND_EXTERNAL = "external"

        fun newInstance() = PlayerChooserFragment()
    }
}
