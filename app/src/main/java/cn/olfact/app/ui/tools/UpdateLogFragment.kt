package cn.olfact.app.ui.tools

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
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
import cn.olfact.core.uikit.dpF

/**
 * 更新日志（H6 / P1-14）：读打包进 APK 的 `assets/CHANGELOG.md`。
 *
 * 为什么读 assets 而不是联网拉 Release：
 * - 关于页的「更新日志」在离线时也必须能看到**当前版本**改了什么；
 * - Release API 只有最新一版正文，且可能限流；
 * - 打包进 APK 的是根目录 `CHANGELOG.md` 的构建时快照：`:app:syncChangelogAssets`
 *   （`app/build.gradle.kts`）在合并 assets 前把它同步到 `build/generated/changelog-assets`，
 *   不再依赖人工复制，避免应用内日志长期落后于仓库。
 *
 * 文件缺失/打包失败时降级：显示说明 + 「在浏览器打开发布页」，不显示空白页。
 */
class UpdateLogFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "更新日志"
        b.header.onBack = { Nav.pop() }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        val changelog = runCatching {
            ctx.assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()

        if (changelog.isNullOrBlank()) {
            b.content.addView(note(
                "当前构建没有打包更新日志文件（assets/$ASSET_NAME）。\n" +
                    "版本更新说明可以直接在发布页查看；这里不影响其它功能。"
            ))
            b.content.addView(sectionTitle("发布页"))
            b.content.addView(settingGroup(
                setting("在浏览器打开发布页", settingUrl(), "查看每个版本的更新说明与下载") {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(settingUrl())))
                    }.onFailure { Nav.toast("没有可用的浏览器") }
                }
            ).also { cardBottomMargin(it) })
            return
        }

        b.content.addView(TextView(ctx).apply {
            // CHANGELOG.md 是纯 Markdown：这里按纯文本展示保留层级（# 标题/列表缩进仍可读），
            // 不为了渲染 Markdown 引一个库（体积与依赖都不划算）。
            text = changelog
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setLineSpacing(ctx.dpF(3f).toFloat(), 1.35f)
            setPadding(0, ctx.dpF(8f), 0, ctx.dpF(24f))
            setTextIsSelectable(true)
        })
    }

    /** 发布页地址：优先用「更新地址」推导（API → 网页），否则回落到仓库 releases。 */
    private fun settingUrl(): String {
        val api = AppSettings.get(K.UPDATE_URL).trim()
        // https://api.github.com/repos/OWNER/REPO/releases/latest → https://github.com/OWNER/REPO/releases
        val match = Regex("""api\.github\.com/repos/([^/]+)/([^/]+)/releases""").find(api)
        return match?.let { "https://github.com/${it.groupValues[1]}/${it.groupValues[2]}/releases" }
            ?: "https://github.com/U707T/olfact/releases"
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ASSET_NAME = "CHANGELOG.md"

        fun newInstance() = UpdateLogFragment()
    }
}
