package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.app.ui.settings.SettingsSurface

/**
 * 开发者选项：开发者模式、日志级别、网页请求日志、运行日志入口。
 *
 * 三项都接真实行为：
 * - [K.DEV_MODE] 控制本页是否显示日志级别与网页日志开关（原版把这两项藏在开发者模式后面）；
 * - [K.LOG_LEVEL] 是「运行日志」页的默认过滤级别（[LogFragment] 读它）；
 * - [K.WEB_LOG] 由 B 组的 `BrowserClient` 采样网页请求，「网络日志」页消费。
 */
class DevFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "开发者选项"
        b.header.onBack = { Nav.pop() }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        val devMode = AppSettings.get(K.DEV_MODE)
        b.content.addView(settingGroup(
            toggle("开发者模式", devMode, "开启后显示日志级别与网页请求日志。普通用户不需要开") { on ->
                AppSettings.set(K.DEV_MODE, on)
                render()
                Nav.toast(if (on) "开发者模式已开启" else "开发者模式已关闭")
            }
        ).also { cardBottomMargin(it) })

        if (!devMode) {
            b.content.addView(note("日志级别与网页请求日志需要先开启开发者模式；「运行日志」随时可以查看。"))
        } else {
            b.content.addView(sectionTitle("日志"))
            b.content.addView(settingGroup(
                setting(
                    "日志级别",
                    SettingsSurface.logLevelOptions()
                        .firstOrNull { it.first == AppSettings.get(K.LOG_LEVEL) }?.second ?: "常规",
                    summary = "决定「运行日志」页默认显示到哪一级"
                ) {
                    val options = SettingsSurface.logLevelOptions()
                    val current = options.indexOfFirst { it.first == AppSettings.get(K.LOG_LEVEL) }.coerceAtLeast(0)
                    Dialogs.choose(ctx, "日志级别", options.map { it.second }, current) { picked ->
                        AppSettings.set(K.LOG_LEVEL, options[picked].first)
                        render()
                    }
                },
                toggle(
                    "网页请求日志",
                    AppSettings.get(K.WEB_LOG),
                    "记录每个网页请求（方法/URL/状态/耗时），主菜单「网络日志」查看；只在排查时开"
                ) { on ->
                    AppSettings.set(K.WEB_LOG, on)
                    Nav.toast(if (on) "已开始记录网页请求，去主菜单「网络日志」查看" else "已停止记录网页请求")
                },
                setting("运行日志", summary = "应用内最近 300 条日志，可按级别过滤") {
                    Nav.push(LogFragment())
                },
                setting("清空运行日志") {
                    cn.olfact.app.data.AppLog.clear()
                    Nav.toast("运行日志已清空")
                }
            ).also { cardBottomMargin(it) })
        }

        b.content.addView(sectionTitle("关于"))
        b.content.addView(settingGroup(
            setting(
                "构建信息",
                "versionCode ${cn.olfact.app.BuildConfig.VERSION_CODE} · ${cn.olfact.app.BuildConfig.BUILD_TYPE}"
            ),
            setting("设备信息", android.os.Build.MODEL + " · Android " + android.os.Build.VERSION.RELEASE) {
                val text = buildString {
                    append("Android ").append(android.os.Build.VERSION.RELEASE)
                    append("（API ").append(android.os.Build.VERSION.SDK_INT).append("）\n")
                    append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
                    append("ABI: ").append(android.os.Build.SUPPORTED_ABIS.joinToString(", "))
                }
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("device-info", text))
                Nav.toast("设备信息已复制")
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "日志只保存在进程内（环形 300 条，不写文件、不申请存储权限）。" +
                "网页请求日志同样只在内存里，退出应用即清空。"
        ))
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance() = DevFragment()
    }
}
