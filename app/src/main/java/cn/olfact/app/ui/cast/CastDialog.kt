package cn.olfact.app.ui.cast

import android.app.Activity
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppLog
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DLNA 投屏弹层（对照原版播放页「快速投屏」的「DLNA 投屏」入口）。
 *
 * 流程：打开即搜索（约 5 秒，显示进度）→ 设备列表（名称 / 类型 / IP）→ 点选后发
 * `SetAVTransportURI` + `Play` → 成功或失败原因。失败不是一句「投屏失败」：没设备、
 * 设备不支持 AVTransport、网络不可达、HTTP 非 2xx、SOAP 错误码分别给中文提示。
 * 「刷新」= 重新搜索。
 *
 * 用 [Sheet] 而不是 DialogFragment：与嗅探结果 / 添加下载等弹层一致，生命周期很短。
 * 弹层关闭会取消协程，正在进行的搜索/投屏请求不会在后台继续跑。
 */
object CastDialog {

    private var current: Sheet? = null

    /**
     * 打开投屏弹层。
     *
     * @param mediaUrl 要投的 http/https 直链（来源页/网页投屏仍走播放页原有入口）。
     * @param title 媒体标题，用于设备端显示与 DIDL-Lite 元数据。
     * @param mimeType 已知 MIME；为空时按 URL 后缀猜。
     */
    fun show(
        activity: Activity,
        mediaUrl: String,
        title: String?,
        mimeType: String? = null,
    ) {
        if (mediaUrl.isBlank()) {
            Nav.toast("没有可投屏的媒体地址")
            return
        }
        dismiss()
        val sheet = Sheet(activity).title("投屏到设备")
        val state = CastState(activity, sheet, mediaUrl, title, mimeType)
        current = sheet
        sheet.setOnDismissListener {
            state.close()
            if (current === sheet) current = null
        }
        sheet.show()
        state.start()
    }

    fun dismiss() {
        current?.dismiss()
        current = null
    }

    /** 一次弹层的状态机；持有协程作用域，弹层关闭即取消所有网络请求。 */
    private class CastState(
        private val activity: Activity,
        private val sheet: Sheet,
        private val mediaUrl: String,
        private val title: String?,
        private val mimeType: String?,
    ) {

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, activity.dpF(8f))
        }
        private val discovery = SsdpDiscovery(activity)
        private val client = DlnaClient()
        private var searchJob: Job? = null

        init {
            sheet.add(content)
        }

        fun start() {
            search()
        }

        fun close() {
            scope.cancel()
        }

        private fun search() {
            searchJob?.cancel()
            renderSearching()
            searchJob = scope.launch {
                AppLog.d(TAG, "开始搜索 DLNA 投屏设备")
                renderDevices(discovery.discover())
            }
        }

        private fun castTo(device: CastDevice) {
            renderProgress("正在连接「${device.friendlyName}」…")
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    client.cast(
                        device = device,
                        mediaUrl = mediaUrl,
                        title = title,
                        mimeType = mimeType ?: CastMedia.mimeFromUrl(mediaUrl),
                    )
                }
                when (result) {
                    CastResult.Success -> {
                        AppLog.i(TAG, "投屏成功：${device.friendlyName}")
                        renderSuccess(device)
                    }
                    is CastResult.Failure -> {
                        AppLog.w(TAG, "投屏失败：${result.error.userMessage}")
                        renderFailure(device, result.error)
                    }
                }
            }
        }

        private fun stopCast(device: CastDevice) {
            renderProgress("正在停止「${device.friendlyName}」…")
            scope.launch {
                val result = withContext(Dispatchers.IO) { client.stop(device) }
                when (result) {
                    CastResult.Success -> {
                        Nav.toast("已停止投屏")
                        renderStopped(device)
                    }
                    is CastResult.Failure -> renderFailure(device, result.error)
                }
            }
        }

        // ---------------- 各状态 ----------------

        private fun renderSearching() {
            content.removeAllViews()
            content.addView(messageText("正在搜索同一 Wi-Fi 下的投屏设备…（最多 5 秒）", topDp = 16f))
            content.addView(indeterminateBar())
            content.addView(noteText("需要电视/盒子与手机连接同一个 Wi-Fi，且电视已开启投屏（DLNA）功能。"))
        }

        private fun renderDevices(result: CastDiscoveryResult) {
            content.removeAllViews()
            if (result.devices.isEmpty()) {
                renderEmpty(result.error)
                return
            }
            content.addView(noteText("发现 ${result.devices.size} 台投屏设备，点击设备开始投屏。"))
            result.devices.forEach { device -> content.addView(deviceRow(device)) }
            content.addView(refreshRow())
            content.addView(noteText(CAST_SCOPE_NOTE))
        }

        private fun renderEmpty(error: CastError?) {
            content.addView(messageText(error?.userMessage ?: CastError.NoDevice.userMessage, topDp = 18f))
            content.addView(noteText(
                "排查顺序：\n" +
                    "1. 电视/盒子与手机连在同一个 Wi-Fi（不要一个连 5G 一个连访客网络）；\n" +
                    "2. 电视已开启投屏/DLNA 功能（不同品牌叫「无线显示」「多屏互动」「投屏」等）；\n" +
                    "3. 路由器开启「AP 隔离」会阻止手机发现局域网设备。"
            ))
            content.addView(refreshRow())
        }

        private fun renderProgress(message: String) {
            content.removeAllViews()
            content.addView(messageText(message, topDp = 18f))
            content.addView(ProgressBar(activity).apply {
                isIndeterminate = true
                indeterminateTintList = ContextCompat.getColorStateList(activity, R.color.media_accent)
                layoutParams = LinearLayout.LayoutParams(activity.dpF(28f), activity.dpF(28f)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = activity.dpF(12f)
                    bottomMargin = activity.dpF(12f)
                }
            })
        }

        private fun renderSuccess(device: CastDevice) {
            content.removeAllViews()
            content.addView(messageText("已投屏到「${device.friendlyName}」", topDp = 18f))
            content.addView(noteText(
                "投屏指令已发送，电视需要几秒缓冲。\n" +
                    "若电视没有画面：\n" +
                    "· 直链可能被防盗链/Referer 限制，电视拿不到手机端的 Cookie；\n" +
                    "· HLS(m3u8) 能否播放取决于电视的解码能力；\n" +
                    "· 部分电视需要在电视端确认「允许投屏」。"
            ))
            content.addView(actionRow("停止投屏") { stopCast(device) })
            content.addView(refreshRow())
            content.addView(noteText(CAST_SCOPE_NOTE))
        }

        private fun renderStopped(device: CastDevice) {
            content.removeAllViews()
            content.addView(messageText("已停止「${device.friendlyName}」的投屏", topDp = 18f))
            content.addView(actionRow("重新投屏") { castTo(device) })
            content.addView(refreshRow())
        }

        private fun renderFailure(device: CastDevice, error: CastError) {
            content.removeAllViews()
            content.addView(messageText(error.userMessage, topDp = 18f))
            content.addView(noteText(
                "可以重试，或换一台设备。DLNA 直投只能播放电视自己能解码的 http 直链，" +
                    "HLS(m3u8) 尤其容易失败。"
            ))
            content.addView(actionRow("重试") { castTo(device) })
            content.addView(refreshRow())
        }

        // ---------------- 构件 ----------------

        private fun deviceRow(device: CastDevice): ListRow = ListRow(activity).apply {
            title = device.friendlyName
            subtitle = listOfNotNull(
                device.typeLabel,
                device.addressLabel,
                device.modelName?.takeIf { it.isNotBlank() && it != device.friendlyName },
            ).joinToString(" · ")
            setIcon(R.drawable.media_ic_cast)
            showChevron(true)
            onRowClick = { castTo(device) }
        }

        private fun refreshRow(): ListRow = ListRow(activity).apply {
            title = "刷新设备列表"
            subtitle = "重新搜索同一 Wi-Fi 下的投屏设备"
            setIcon(R.drawable.ic_refresh)
            onRowClick = { search() }
        }

        private fun actionRow(label: String, onClick: () -> Unit): View =
            ListRow(activity).apply {
                title = label
                showChevron(true)
                onRowClick = onClick
            }

        private fun indeterminateBar(): View =
            ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                indeterminateTintList = ContextCompat.getColorStateList(activity, R.color.media_accent)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    activity.dpF(2f),
                ).apply {
                    leftMargin = activity.dpF(20f)
                    rightMargin = activity.dpF(20f)
                }
            }

        private fun messageText(text: String, topDp: Float = 12f): TextView =
            TextView(activity).apply {
                this.text = text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(activity, R.color.media_text_primary))
                gravity = Gravity.CENTER
                setPadding(activity.dpF(20f), activity.dpF(topDp), activity.dpF(20f), activity.dpF(6f))
                setLineSpacing(0f, 1.3f)
            }

        private fun noteText(text: String): TextView =
            TextView(activity).apply {
                this.text = text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(activity, R.color.media_text_secondary))
                setPadding(activity.dpF(20f), activity.dpF(10f), activity.dpF(20f), activity.dpF(6f))
                setLineSpacing(0f, 1.4f)
            }

        private companion object {
            const val TAG = "cast"
            const val CAST_SCOPE_NOTE =
                "仅支持 DLNA/UPnP（MediaRenderer）投屏直链；网页投屏、遥控投屏不在支持范围，" +
                    "需要外部 Cast 应用时仍可从播放页选择。"
        }
    }
}
