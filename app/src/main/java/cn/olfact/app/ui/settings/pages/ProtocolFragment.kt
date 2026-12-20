package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.dpF

/** 协议页：用户协议 / 隐私政策 / 开源许可，纯静态文本（白卡片承载，和设置子页同一视觉）。 */
class ProtocolFragment : Fragment(R.layout.fragment_page) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        val id = requireArguments().getString(ARG_ID) ?: "terms"
        b.header.title = when (id) {
            "privacy" -> "隐私政策"
            "licenses" -> "开源许可"
            else -> "用户协议"
        }
        b.header.onBack = { Nav.pop() }

        val ctx = requireContext()
        val (sections, footer) = when (id) {
            "privacy" -> PRIVACY_SECTIONS to PRIVACY_FOOTER
            "licenses" -> LICENSE_SECTIONS to LICENSE_FOOTER
            else -> TERMS_SECTIONS to TERMS_FOOTER
        }
        sections.forEach { (title, body) ->
            b.content.addView(sectionTitle(title))
            b.content.addView(settingGroup(bodyBlock(ctx, body)).also { cardBottomMargin(it) })
        }
        b.content.addView(note(footer))
    }

    private fun bodyBlock(ctx: android.content.Context, body: String): TextView =
        TextView(ctx).apply {
            text = body
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setLineSpacing(0f, 1.55f)
            setPadding(ctx.dpF(20f), ctx.dpF(16f), ctx.dpF(20f), ctx.dpF(16f))
            setTextIsSelectable(true)
        }

    private fun settingGroup(vararg views: View): SettingGroup =
        SettingGroup(requireContext()).apply { views.forEach { addPlain(it) } }

    companion object {
        private const val ARG_ID = "id"
        fun newInstance(id: String) = ProtocolFragment().apply {
            arguments = Bundle().apply { putString(ARG_ID, id) }
        }

        private const val TERMS_FOOTER = "以上为摘要，完整条款以随应用发布的版本为准。"
        private const val PRIVACY_FOOTER = "如对本政策有疑问，可在「关于与帮助 → 问题反馈」里提出。"
        private const val LICENSE_FOOTER = "图标：部分沿用原版应用素材，仅用于界面复刻与个人使用。"

        private val TERMS_SECTIONS = listOf(
            "概述" to "嗅觉浏览器 用户协议（摘要）\n本应用是本地浏览器工具，不提供任何内容源。",
            "使用" to "1. 你访问的网页内容由对应网站提供，需遵守该网站的服务条款与当地法律。\n" +
                "2. 广告拦截、脚本注入等功能只作用于你自己的设备与浏览会话。",
            "数据与责任" to "3. 本应用不上传浏览记录、书签与密钥；备份文件默认保存在本机。\n" +
                "4. 软件按「现状」提供，不对第三方页面的可用性作担保。"
        )

        private val PRIVACY_SECTIONS = listOf(
            "收集与存储" to "我们收集什么：不收集。\n" +
                "存储在哪：设置、书签、历史、标签页均保存在应用私有目录；AI 密钥与 WebDAV 密码用 Keystore 加密。",
            "网络请求" to "访问网页、更新 DNS/广告规则、使用 AI 或同步备份时，应用会直接连接对应服务提供方；" +
                "除你配置的 WebDAV/AI 服务外，不经过本应用的中转服务器。\n" +
                "DoH：开启后 DNS 查询直接发往你选择的加密 DNS 上游；默认是内置多上游自动选择，也可手动指定。" +
                "Android 系统私有 DNS（DoT）需另行在系统设置里开启。\n" +
                "WebRTC：默认关闭，页面拿不到 RTCPeerConnection 等接口，摄像头/麦克风采集请求会被拒绝；" +
                "在「隐私与安全 → 允许 WebRTC」打开并授予系统权限后才可采集。",
            "权限与删除" to "权限：联网、网络状态、相机（扫码与网页视频采集）、麦克风（仅 WebRTC 开启并授权后）、" +
                "定位（仅开启「允许网页获取位置」并授权后）、通知与前台服务（下载）、" +
                "局域网（DLNA 投屏）、安装包安装状态（安装完成后自动清理）。\n" +
                "删除数据：设置 → 隐私与安全 → 退出时清除数据 / 清除 Cookie，或直接清除应用数据。"
        )

        private val LICENSE_SECTIONS = listOf(
            "第三方组件" to "AndroidX / AppCompat / Material Components — Apache License 2.0\n" +
                "Kotlin / kotlinx.coroutines / kotlinx.serialization — Apache License 2.0\n" +
                "OkHttp — Apache License 2.0\n" +
                "Media3 (ExoPlayer) — Apache License 2.0\n" +
                "Room / DataStore / WorkManager — Apache License 2.0\n" +
                "ZXing (core) — Apache License 2.0\n" +
                "CameraX — Apache License 2.0\n" +
                "adblock-rust (Brave) — Mozilla Public License 2.0"
        )
    }
}
