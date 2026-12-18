package cn.olfact.app.ui.settings.pages

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.BuildConfig
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.HomeK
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
import cn.olfact.core.uikit.dpF
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 关于与帮助（H6 / P1-14，原版 docs/refs/10-设置-关于与帮助.jpg）。
 *
 * 对齐截图的两张卡：
 * 1. 当前版本 + 更新日志 / 检查更新 / 自动检查更新 / 新版地址；
 * 2. 开源地址 / 使用协议 / 隐私政策（本应用另有开源许可、问题反馈，放在同一组保持可点）。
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

        val hero = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, ctx.dpF(8f), 0, ctx.dpF(8f))
        }
        hero.addView(ImageView(ctx).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(ctx.dpF(72f), ctx.dpF(72f))
        })
        hero.addView(TextView(ctx).apply {
            text = getString(R.string.app_name)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, ctx.dpF(10f), 0, 0)
        })
        hero.addView(TextView(ctx).apply {
            text = "v${BuildConfig.VERSION_NAME} · ${getString(R.string.app_slogan)}"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_secondary))
            setPadding(0, ctx.dpF(4f), 0, 0)
        })
        b.content.addView(hero)

        b.content.addView(settingGroup(
            setting("当前版本：${BuildConfig.VERSION_NAME}", "更新日志") {
                Nav.push(UpdateLogFragment.newInstance())
            },
            setting(
                "检查更新",
                if (checking) "检查中…" else lastCheckLabel(),
                "通过 GitHub Release 检查是否有新版本"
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
            setting("新版地址", releasePageLabel(), "打开发布页查看下载与完整更新说明") {
                openUrl(releasePageUrl())
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("其它"))
        b.content.addView(settingGroup(
            setting("开源地址", "github.com/U707T/olfact") { openUrl(REPO_URL) },
            setting("使用协议") { Nav.push(ProtocolFragment.newInstance("terms")) },
            setting("隐私政策") { Nav.push(ProtocolFragment.newInstance("privacy")) },
            setting("开源许可") { Nav.push(ProtocolFragment.newInstance("licenses")) },
            setting("问题反馈") { openUrl("$REPO_URL/issues") }
        ).also { cardBottomMargin(it) })

        val activity = requireActivity()
        val isDefault = (activity as? MainActivity)?.isDefaultBrowser() == true
        b.content.addView(sectionTitle("浏览器"))
        b.content.addView(settingGroup(
            setting(
                "设为默认浏览器",
                if (isDefault) "已生效" else "点击申请",
                if (isDefault) "外部链接会直接进本应用" else "通过系统角色管理申请 ROLE_BROWSER"
            ) {
                (activity as? MainActivity)?.requestDefaultBrowser() ?: Nav.toast("当前环境不支持")
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note("构建信息：versionCode ${BuildConfig.VERSION_CODE} · ${BuildConfig.BUILD_TYPE} · minSdk 24 · targetSdk 37"))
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
                        "当前版本：${result.current}\n最新版本：${result.latest.version}\n\n是否打开发布页？",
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
