package cn.olfact.app.ui.settings.pages

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import cn.olfact.app.BuildConfig
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.HomeK
import cn.olfact.app.data.K
import cn.olfact.app.data.UaSettings
import cn.olfact.app.data.UpdateChecker
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.app.ui.tools.UpdateLogFragment
import cn.olfact.app.ui.settings.SettingsPageFragment
import cn.olfact.app.ui.settings.pages.UaFragment
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 关于与帮助（H6 / P1-14，原版 docs/refs/10-设置-关于与帮助.jpg）。
 *
 * 对齐截图（docs/refs/10-设置-关于与帮助.jpg）的两张卡：
 * 1. 当前版本 + 更新日志 / 检查更新 / 自动检查更新 / 新版地址；
 * 2. 开源地址 / 使用协议 / 隐私政策。
 * 其余（开源许可、问题反馈、设为默认浏览器、构建信息）放在后面独立分组，不挤占原版前两张卡。
 * 原版的大标题 + 白卡片即整页视觉：不再在卡片上方插品牌大图 hero，否则首张卡片会被推离原版位置。
 * 原版的「版本 6.82」用的是纯版本号，这里显示 `BuildConfig.VERSION_NAME`（含 rc 号，便于回报问题）。
 *
 * 检查更新走 [UpdateChecker]（GitHub Release API），结果三态都有明确反馈：
 * - 有新版 → 弹窗显示当前/最新版本与发布页，可直接打开；
 * - 已最新 → Toast；
 * - 失败 → 弹窗给出可操作原因（限流/超时/地址配置错误），不静默。
 */
class AboutFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private var checking = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "关于与帮助"
        b.header.onBack = { Nav.pop() }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        // 第一张卡就是原版的版本与更新（版本号 + 更新日志作为值，点行打开日志）。
        b.content.addView(settingGroup(
            setting("当前版本：${BuildConfig.VERSION_NAME}", value = "更新日志") {
                Nav.push(UpdateLogFragment.newInstance())
            },
            setting(
                "检查更新",
                value = if (checking) "检查中…" else lastCheckLabel(),
                summary = "通过 GitHub Release 检查是否有新版本"
            ) {
                if (!checking) checkForUpdate()
            },
            toggle(
                "自动检查更新",
                AppSettings.get(HomeK.AUTO_UPDATE),
                "启动时静默检查（每 22 小时最多一次），失败不打扰"
            ) { checked ->
                AppSettings.set(HomeK.AUTO_UPDATE, checked)
                if (checked) {
                    // 刚打开就查一次：否则用户要等下一次冷启动才知道有没有新版。
                    checkForUpdate()
                }
            },
            // 长 URL 放 summary：value 是单行且不截断，直接放 URL 会把左侧标题挤成一列单字。
            setting("新版地址", value = "打开发布页", summary = "发布页：${releasePageLabel()}") {
                openUrl(releasePageUrl())
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(settingGroup(
            setting("开源地址", value = "github.com/U707T/olfact") { openUrl(REPO_URL) },
            setting("使用协议") { Nav.push(ProtocolFragment.newInstance("terms")) },
            setting("隐私政策") { Nav.push(ProtocolFragment.newInstance("privacy")) }
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("其它"))
        b.content.addView(settingGroup(
            setting("开源许可") { Nav.push(ProtocolFragment.newInstance("licenses")) },
            setting("问题反馈", value = "GitHub Issues") { openUrl("$REPO_URL/issues") },
            setting("使用帮助", value = "搜索使用说明与常见问题") { Nav.push(HelpFragment()) }
        ).also { cardBottomMargin(it) })

        val activity = requireActivity()
        val isDefault = (activity as? MainActivity)?.isDefaultBrowser() == true
        b.content.addView(sectionTitle("浏览器"))
        b.content.addView(settingGroup(
            setting(
                "设为默认浏览器",
                value = if (isDefault) "已生效" else "点击申请",
                summary = if (isDefault) "外部链接会直接进本应用" else "通过系统角色管理申请 ROLE_BROWSER"
            ) {
                (activity as? MainActivity)?.requestDefaultBrowser() ?: Nav.toast("当前环境不支持")
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(settingGroup(
            setting("构建信息", value = "versionCode ${BuildConfig.VERSION_CODE} · ${BuildConfig.BUILD_TYPE}"),
            setting("UA 切换", value = UaSettings.currentLabel(), summary = "当前全局 UA 预设；按站点覆盖在网站配置里") {
                Nav.pushOverlay(UaFragment())
            },
            setting(
                "WebRTC 与隐私",
                value = if (AppSettings.get(K.PRIVACY_WEBRTC_ENABLED)) "WebRTC 已允许" else "WebRTC 已关闭",
                summary = "默认关闭 WebRTC 与拒绝采集；在「隐私与安全」里调整"
            ) {
                Nav.push(SettingsPageFragment.newInstance("privacy"))
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note("minSdk 24 · targetSdk 37 · 仅内置简体中文"))
    }

    private fun lastCheckLabel(): String {
        val at = AppSettings.get(HomeK.UPDATE_CHECK_AT)
        if (at <= 0L) return "上次：从未检查"
        val text = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
        return "上次：$text"
    }

    private fun checkForUpdate() {
        checking = true
        render()
        Nav.toast("正在检查更新…")
        UpdateChecker.check(requireContext().applicationContext) { result ->
            checking = false
            if (isAdded && binding != null) render()
            if (!isAdded) return@check
            when (result) {
                is UpdateChecker.Result.Found -> {
                    val url = result.latest.url.ifBlank { releasePageUrl() }
                    Dialogs.confirm(
                        requireContext(),
                        "发现新版本 ${result.latest.version}",
                        buildString {
                            append("当前版本：${result.current}\n最新版本：${result.latest.version}")
                            result.latest.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                                val excerpt = notes.lines().take(8).joinToString("\n").take(400)
                                append("\n\n更新说明：\n$excerpt")
                            }
                            append("\n\n是否打开发布页？")
                        },
                        positiveLabel = "打开发布页"
                    ) {
                        openUrl(url)
                    }
                }
                is UpdateChecker.Result.UpToDate ->
                    Nav.toast("已是最新版本（${result.current}）")
                is UpdateChecker.Result.Failed ->
                    Dialogs.confirm(requireContext(), "检查更新失败", result.message, positiveLabel = "打开新版地址") {
                        openUrl(releasePageUrl())
                    }
            }
        }
    }

    /** 新版地址：默认从 UPDATE_URL（GitHub API）推导网页地址；用户改成自定义地址时直接显示原值。 */
    private fun releasePageUrl(): String {
        val configured = AppSettings.get(HomeK.UPDATE_URL).trim()
        if (configured.isEmpty()) return "$REPO_URL/releases"
        val match = Regex("""api\.github\.com/repos/([^/]+)/([^/]+)/releases""").find(configured)
        return match?.let { "https://github.com/${it.groupValues[1]}/${it.groupValues[2]}/releases" } ?: configured
    }

    private fun releasePageLabel(): String = releasePageUrl().removePrefix("https://").removePrefix("http://")

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure { Nav.toast("没有可用的浏览器") }
    }

    override fun onResume() {
        super.onResume()
        // 从系统角色授权页回来时更新「设为默认浏览器」的状态；检查中不重绘，避免打断提示。
        if (!checking) render()
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val REPO_URL = "https://github.com/U707T/olfact"

        fun newInstance() = AboutFragment()
    }
}
