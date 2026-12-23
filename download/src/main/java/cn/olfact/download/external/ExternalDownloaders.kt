package cn.olfact.download.external

import android.content.Context
import android.content.Intent
import android.net.Uri
import cn.olfact.download.DownloadPolicy
import cn.olfact.download.DownloadSpec

data class ExternalDownloader(
    val packageName: String,
    val label: String,
    /** 有些下载器要求 ACTION_SEND 而不是 ACTION_VIEW。 */
    val useSend: Boolean = false,
    /** 传 URL 的 extra key（null 表示只靠 data）。 */
    val urlExtraKey: String? = null,
)

/**
 * 委派给外部下载器（11 种）。全部是 deeplink / ACTION_VIEW，
 * 不依赖任何 SDK，没装就自动过滤掉。
 */
object ExternalDownloaders {

    val TARGETS: List<ExternalDownloader> = listOf(
        ExternalDownloader("com.dv.adm", "ADM"),
        ExternalDownloader("com.dv.adm.premium", "ADM Pro"),
        ExternalDownloader("idm.internet.download.manager", "1DM"),
        ExternalDownloader("idm.internet.download.manager.plus", "1DM+"),
        ExternalDownloader("com.freedownloadmanager.fdm", "Free Download Manager"),
        ExternalDownloader("com.gianlu.aria2app", "Aria2App"),
        ExternalDownloader("com.gianlu.aria2android", "Aria2 Android"),
        ExternalDownloader("com.xunlei.downloadprovider", "迅雷"),
        ExternalDownloader("com.zlobrynya.loader.droid", "Loader Droid"),
        ExternalDownloader("com.turbo.download.manager", "Turbo Download Manager"),
        ExternalDownloader("com.m3u8.downloader", "M3U8 Downloader"),
        ExternalDownloader("com.utorrent.client", "µTorrent"),
    )

    fun available(context: Context): List<ExternalDownloader> = TARGETS.filter { installed(context, it.packageName) }

    /** 包名 → 展示名（设置页「下载器」列表用）；不认识返回包名本身。 */
    fun labelOf(packageName: String): String =
        TARGETS.firstOrNull { it.packageName == packageName }?.label ?: packageName

    fun find(packageName: String): ExternalDownloader? =
        TARGETS.firstOrNull { it.packageName == packageName }

    fun installed(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)

    fun buildIntent(spec: DownloadSpec, target: ExternalDownloader): Intent {
        val uri = Uri.parse(spec.url)
        return if (target.useSend) {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, spec.url)
                setPackage(target.packageName)
            }
        } else {
            Intent(Intent.ACTION_VIEW).apply {
                // setData 之后再 setType 会把 data 清掉：外部下载器拿到的是一张没有地址的
                // 空 Intent。必须用 setDataAndType。
                setDataAndType(uri, spec.mimeType ?: "application/octet-stream")
                setPackage(target.packageName)
                target.urlExtraKey?.let { putExtra(it, spec.url) }
                spec.referer?.let { putExtra("referer", it) }
                spec.userAgent?.let { putExtra("useragent", it) }
                putExtra("title", spec.fileName)
            }
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** 返回 true 表示成功唤起；false 表示目标没装 / 不接受这个 Intent。 */
    fun launch(context: Context, spec: DownloadSpec, target: ExternalDownloader): Boolean {
        if (!installed(context, target.packageName)) return false
        return runCatching {
            context.startActivity(buildIntent(spec, target))
            true
        }.getOrDefault(false)
    }

    /**
     * 按 `dl.downloader = external` 委派（原版 01「其它下载器」）。
     *
     * 三级降级：
     * 1. 用户显式选的包名（[preferredPackage]）装了 → 用它；
     * 2. 没装 → 用系统里任意一个已装的外部下载器；
     * 3. 一个都没有 / 唤起失败 → 返回 null，由调用方回退内置引擎并提示
     *    （绝不静默丢下载请求）。
     *
     * 没固定包名时走系统选择器；没有可处理实际请求的候选时回退内置。
     *
     * @return 实际委派的包名；空串 = 已弹系统选择器；null = 需要回退内置
     */
    fun dispatch(context: Context, spec: DownloadSpec, preferredPackage: String?): String? {
        if (preferredPackage.isNullOrBlank()) {
            return if (launchChooser(context, spec)) "" else null
        }
        val target = DownloadPolicy.chooseExternal(
            preferred = preferredPackage,
            installed = { installed(context, it) }
        ) ?: return null
        val downloader = find(target) ?: return null
        return if (launch(context, spec, downloader)) target else null
    }

    /** 委派说明文案（对话框「下载器说明」与设置页共用）。 */
    fun describe(context: Context): String {
        val installedList = available(context)
        if (installedList.isEmpty()) {
            return "其它下载器：把链接交给系统里已安装的 ADM / 1DM / 迅雷 等外部下载器。当前没有检测到已安装的外部下载器，" +
                "选择「其它下载器」时会自动回退到内置下载器。"
        }
        return "其它下载器：把链接交给系统里已安装的 ADM / 1DM / 迅雷 等外部下载器。当前可用：" +
            installedList.joinToString("、") { it.label } + "。"
    }

    /** 没有明确目标时弹系统选择器。 */
    fun launchChooser(context: Context, spec: DownloadSpec): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse(spec.url),
                spec.mimeType ?: "application/octet-stream"
            )
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            // ACTION_CHOOSER 本身总能打开，检查其内层请求（清单已声明下载器包可见性）。
            val candidates = context.packageManager.queryIntentActivities(
                intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )
            if (candidates.none { it.activityInfo?.packageName?.let { pkg -> pkg != context.packageName } == true }) {
                return false
            }
            context.startActivity(Intent.createChooser(intent, "选择下载器").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
