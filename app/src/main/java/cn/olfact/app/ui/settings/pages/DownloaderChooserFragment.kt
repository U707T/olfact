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
import cn.olfact.download.DownloaderKind
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.SettingItem
import cn.olfact.download.external.ExternalDownloaders

/**
 * 选择下载器：内置 / 系统 DownloadManager / 已安装的外部下载器。
 *
 * 写 `dl.downloader`（builtin / system / external）与 `dl.external_pkg`。
 * D 组的入队路径按这两个键委派：external 走 [ExternalDownloaders] 的 Intent，
 * 目标没装或唤起失败时回退内置引擎——所以这里只列出「本机真的装了」的外部下载器。
 *
 * 键定义本轮暂放在 `AppSettings.K`（计划 §3.1 要求由 download 模块的 DownloadKeys 转发，
 * D 组迁移后这里不用改，DataStore 按 key 名取同一份值）。
 */
class DownloaderChooserFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "选择下载器"
        b.header.onBack = { Nav.pop() }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        b.content.addView(sectionTitle("内置与系统"))
        b.content.addView(settingGroup(
            choice(
                title = DownloaderKind.BUILTIN.label + "（推荐）",
                summary = "多线程分块、断点续传、M3U8 合并、分块大小与线程数设置都生效",
                backend = DownloaderKind.BUILTIN.id,
                pkg = ""
            ),
            choice(
                title = DownloaderKind.SYSTEM.label,
                summary = "交给系统 DownloadManager：耗电低、可从通知栏管理，但不支持 M3U8 合并",
                backend = DownloaderKind.SYSTEM.id,
                pkg = ""
            )
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("外部下载器"))
        val targets = ExternalDownloaders.available(ctx)
        val group = SettingGroup(ctx)
        // 不指定包名时 D 组的入队路径会弹系统选择器：Android 11+ 包可见性受限时仍然可用。
        group.addRow(
            choice(
                title = "由系统选择（每次弹出应用列表）",
                summary = "不固定某个下载器；装了多个下载器时每次自己选",
                backend = DownloaderKind.EXTERNAL.id,
                pkg = ""
            )
        )
        targets.forEach { target ->
            group.addRow(
                choice(
                    title = target.label,
                    summary = target.packageName,
                    backend = DownloaderKind.EXTERNAL.id,
                    pkg = target.packageName
                )
            )
        }
        b.content.addView(group)
        cardBottomMargin(group)
        if (targets.isEmpty()) {
            b.content.addView(note(
                "没列出具体下载器：Android 11 起应用列表受包可见性限制（需要 manifest 的 <queries> 声明）。" +
                    "先用「由系统选择」也能委派；唤起失败时下载会回退内置引擎。"
            ))
        }

        b.content.addView(sectionTitle("当前选择"))
        b.content.addView(settingGroup(
            setting("下载器", SettingsSurface.downloaderLabel(AppSettings.get(K.DL_DOWNLOADER))),
            setting("外部下载器", AppSettings.get(K.DL_EXTERNAL_PKG).ifBlank { "由系统选择" }),
            setting("恢复内置下载器") {
                AppSettings.set(K.DL_DOWNLOADER, DownloaderKind.BUILTIN.id)
                AppSettings.set(K.DL_EXTERNAL_PKG, "")
                Nav.toast("已恢复内置下载器")
                render()
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "外部下载器只能收到地址与文件名，Cookie / Referer 等请求头不一定被接收；" +
                "需要登录态的站内文件建议用内置下载器。"
        ))
    }

    /** 单选行：勾选即写入两个键，再整页重画以同步勾选态。 */
    private fun choice(title: String, summary: String?, backend: String, pkg: String): SettingItem =
        SettingItem(requireContext()).apply {
            this.title = title
            this.summary = summary
            mode = SettingItem.Mode.CHECKBOX
            isCheckedItem = AppSettings.get(K.DL_DOWNLOADER) == backend &&
                (backend != DownloaderKind.EXTERNAL.id || AppSettings.get(K.DL_EXTERNAL_PKG) == pkg)
            onCheckedChange = {
                AppSettings.set(K.DL_DOWNLOADER, backend)
                AppSettings.set(K.DL_EXTERNAL_PKG, pkg)
                render()
                Nav.toast(
                    if (backend == DownloaderKind.EXTERNAL.id) "已改为外部下载器：$title" else "已改为$title"
                )
            }
        }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance() = DownloaderChooserFragment()
    }
}
