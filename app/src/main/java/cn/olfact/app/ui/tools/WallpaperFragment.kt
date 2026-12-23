package cn.olfact.app.ui.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.HomeWallpaperStore
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.core.home.HomeWallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主页壁纸管理（P1-13 / H3，原版 docs/refs/19「主页背景壁纸 / 主页图标颜色 / 主页壁纸管理 / 主页随机壁纸」）。
 *
 * 四件事集中在这一页，设置页只放跳转行：
 * 1. 主页背景壁纸：默认 / 自定义 / 随机（写 `ui.home_wallpaper`）；
 * 2. 主页图标颜色：默认 / 浅色 / 深色 / 自定义色（写 `ui.home_icon_color`）；
 * 3. 壁纸管理：导入（SAF，一次授权）/ 预览 / 应用 / 删除；
 * 4. 随机壁纸：等价于把模式切成随机，并在没有壁纸时给出明确引导而不是「打开了没反应」。
 *
 * 首页在 `onResume` 重新读设置，所以这里改完返回首页立即生效，无需重启（验收标准）。
 */
class WallpaperFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    /**
     * 「主页随机壁纸」勾选时还没有壁纸：选完图要落到「随机」而不是导入默认的「自定义」。
     * 用户取消选图时，（AUD-03）勾选框必须回到未勾选，所以导入成功后也由这里决定最终模式。
     */
    private var pendingRandomAfterImport = false

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            // 取消选图：勾选框不能停在「已勾选」而设置没生效（AUD-03）。
            pendingRandomAfterImport = false
            render()
            return@registerForActivityResult
        }
        importPickedImage(uri)
    }

    /**
     * 导入放到 IO 线程：云盘 SAF URI 的整图复制可能阻塞数秒，在主线程直接读会 ANR。
     * 完成后回主线程提示并重画壁纸列表。
     */
    private fun importPickedImage(uri: Uri) {
        val appContext = requireContext().applicationContext
        // 同步取走本次导入的目标模式并清空标记：导入期间页面可能重画或再次选图，
        // 不能让后续操作改掉这次导入的落库结果。
        val openRandom = pendingRandomAfterImport
        pendingRandomAfterImport = false
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) { HomeWallpaperStore.import(appContext, uri) }
            // 已经离开这一页（视图销毁/片段移除）时不再提示；文件已经安全落盘。
            if (!isAdded || view == null) return@launch
            if (imported != null) {
                if (openRandom) {
                    // 用户本意是「开启随机」，导入成功后按随机落库，而不是停在导入默认的自定义模式。
                    HomeWallpaperStore.setMode(requireContext(), HomeWallpaper.MODE_RANDOM)
                    Nav.toast("已导入壁纸并开启随机：${imported.name}")
                } else {
                    Nav.toast("已导入并应用：${imported.name}")
                }
            } else {
                Nav.toast("导入失败：请选择有效的图片文件")
            }
            render()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "主页壁纸"
        b.header.onBack = { Nav.pop() }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        b.content.addView(sectionTitle("主页外观"))
        b.content.addView(settingGroup(
            setting(
                "主页背景壁纸",
                HomeWallpaperStore.modeLabel(ctx),
                "默认使用原版静态首页；自定义用你选定的图片；随机每次进入首页换一张"
            ) {
                val modes = listOf(HomeWallpaper.MODE_DEFAULT, HomeWallpaper.MODE_CUSTOM, HomeWallpaper.MODE_RANDOM)
                val labels = modes.map { HomeWallpaper.modeLabel(it) }
                val current = modes.indexOf(HomeWallpaperStore.mode(ctx)).coerceAtLeast(0)
                Dialogs.choose(ctx, "主页背景壁纸", labels, current) { index ->
                    val mode = modes[index]
                    when {
                        // 选自定义但还没有任何壁纸：直接拉起导入，不让用户面对一个空状态。
                        mode == HomeWallpaper.MODE_CUSTOM && HomeWallpaperStore.files(ctx).isEmpty() -> {
                            pendingRandomAfterImport = false
                            Nav.toast("先导入一张壁纸")
                            pickImage.launch("image/*")
                        }
                        mode == HomeWallpaper.MODE_RANDOM && HomeWallpaperStore.files(ctx).isEmpty() -> {
                            // 选「随机」但还没有壁纸：导入成功后落到随机模式（AUD-03 同一口径）。
                            pendingRandomAfterImport = true
                            Nav.toast("先导入壁纸后才能随机")
                            pickImage.launch("image/*")
                        }
                        else -> {
                            HomeWallpaperStore.setMode(ctx, mode)
                            render()
                        }
                    }
                }
            },
            setting("主页图标颜色", HomeWallpaperStore.iconColorLabel(ctx), "壁纸较深时用「浅色」保证图标可读") {
                val presets = listOf("", "light", "dark")
                val labels = presets.map { HomeWallpaper.iconColorLabel(it) } + "自定义颜色"
                val current = presets.indexOf(HomeWallpaperStore.iconColor(ctx)).coerceAtLeast(0)
                Dialogs.choose(ctx, "主页图标颜色", labels, current) { index ->
                    if (index == labels.lastIndex) {
                        Dialogs.inputValidated(
                            ctx,
                            "自定义图标颜色",
                            initial = HomeWallpaperStore.iconColor(ctx).takeIf { it.startsWith("#") } ?: "#62A6FB",
                            hint = "#RRGGBB 或 #AARRGGBB",
                            validate = { input ->
                                if (HomeWallpaper.parseColor(input) == null) "请输入 #RRGGBB 形式的颜色" else null
                            }
                        ) { value ->
                            HomeWallpaperStore.setIconColor(ctx, value.trim())
                            render()
                        }
                    } else {
                        HomeWallpaperStore.setIconColor(ctx, presets[index])
                        render()
                    }
                }
            },
            toggle(
                "主页随机壁纸",
                HomeWallpaperStore.mode(ctx) == HomeWallpaper.MODE_RANDOM,
                "开启后每次进入首页从壁纸管理里随机挑一张"
            ) { checked ->
                if (checked && HomeWallpaperStore.files(ctx).isEmpty()) {
                    Nav.toast("先导入一张壁纸")
                    // SettingItem 在回调前已经翻转了勾选框：这里立刻按真实设置重画，
                    // 否则用户取消选图后会看到一个「勾着但没生效」的开关（AUD-03）。
                    pendingRandomAfterImport = true
                    render()
                    pickImage.launch("image/*")
                    return@toggle
                }
                pendingRandomAfterImport = false
                HomeWallpaperStore.setMode(ctx, if (checked) HomeWallpaper.MODE_RANDOM else HomeWallpaper.MODE_DEFAULT)
                render()
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("壁纸管理"))
        val files = HomeWallpaperStore.files(ctx)
        b.content.addView(settingGroup(
            setting("导入壁纸", summary = "从相册 / 文件选择图片；导入后会立即应用") { pickImage.launch("image/*") }
        ).also { cardBottomMargin(it) })

        if (files.isEmpty()) {
            b.content.addView(note("还没有导入壁纸。导入后会出现在下面，可预览、应用或删除；壁纸保存在应用私有目录。"))
        } else {
            val group = settingGroup()
            files.forEach { file ->
                val row = setting(
                    wallpaperLabel(file),
                    if (HomeWallpaperStore.customPath(ctx) == file.absolutePath) "当前使用" else "点击操作"
                ) {
                    Dialogs.choose(ctx, "壁纸操作", listOf("预览", "设为首页壁纸", "删除"), 0) { index ->
                        when (index) {
                            0 -> showPreview(file)
                            1 -> {
                                HomeWallpaperStore.setCustomWallpaper(ctx, file)
                                Nav.toast("已应用为首页壁纸")
                                render()
                            }
                            else -> Dialogs.confirm(
                                ctx,
                                "删除壁纸",
                                "删除后无法恢复（原图不会被删除）。继续？",
                                danger = true,
                                positiveLabel = "删除"
                            ) {
                                if (HomeWallpaperStore.delete(ctx, file)) Nav.toast("已删除")
                                render()
                            }
                        }
                    }
                }
                // 长按直接进删除确认，比先进「操作」再选更快。
                row.setOnLongClickListener {
                    Dialogs.confirm(ctx, "删除壁纸", "删除「${wallpaperLabel(file)}」？", danger = true, positiveLabel = "删除") {
                        if (HomeWallpaperStore.delete(ctx, file)) Nav.toast("已删除")
                        render()
                    }
                    true
                }
                group.addRow(row)
            }
            b.content.addView(group.also { cardBottomMargin(it) })
        }

        b.content.addView(note(
            "共 ${files.size} 张壁纸。${HomeWallpaperStore.openWallpaperFolderHint()}\n" +
                "「主页图标颜色」只作用于首页 5 个圆形入口：默认保留原版彩色圆底；浅色/深色为半透明圆底 + 自动对比字形。"
        ))
    }

    private fun wallpaperLabel(file: File): String {
        val time = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(file.lastModified()))
        val kb = (file.length() / 1024).coerceAtLeast(1)
        return "壁纸 · $time · ${kb}KB"
    }

    /** 预览：按屏幕宽度降采样解码，避免大图直接把内存打满。 */
    private fun showPreview(file: File) {
        val bitmap = decodePreview(file)
        if (bitmap == null) {
            Nav.toast("无法读取这张图片")
            return
        }
        val ctx = requireContext()
        val dialog = android.app.Dialog(ctx)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.settings_bg_dialog)
            clipToOutline = true
            setPadding(0, 0, 0, 0)
        }
        container.addView(ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(bitmap)
            contentDescription = "壁纸预览"
        }, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0
        ).apply { weight = 1f })
        container.addView(TextView(ctx).apply {
            text = "点按关闭"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_secondary))
            gravity = android.view.Gravity.CENTER
            setPadding(0, dpLocal(10), 0, dpLocal(10))
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        dialog.setContentView(
            container,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.setOnDismissListener { bitmap.recycle() }
        container.setOnClickListener { dialog.dismiss() }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.9f).toInt(),
            (resources.displayMetrics.heightPixels * 0.7f).toInt()
        )
        dialog.window?.setDimAmount(0.6f)
        dialog.window?.setGravity(android.view.Gravity.CENTER)
    }

    private fun decodePreview(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        val target = (resources.displayMetrics.widthPixels * 0.9f).toInt().coerceAtLeast(1)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, options)
    }.getOrNull()

    private fun dpLocal(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }
}
