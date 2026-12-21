package cn.olfact.app.ui.tools

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.HomeK
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * 首次启动协议门禁（P2-13 / A8）。
 *
 * 契约（计划 §3.2）：`fun ensure(activity: MainActivity): Boolean`，B 组在 `MainActivity.onCreate`
 * 里调用一次；返回 **true = 本次冷启动是首次启动并已弹出协议**。
 *
 * 行为约定：
 * - 已经同意过 → 返回 false，什么都不做（后续冷启动零成本）；
 * - 未同意 → 弹出协议摘要对话框，浮在当前界面之上；**不阻塞 UI 初始化**，B 组拿到 true 也不需要 return，
 *   用户同意后关窗即可正常使用（避免「门禁先挡住所有初始化」导致返回栈/底栏状态错乱的旧问题）；
 * - 点「不同意」→ 记日志后 `activity.finish()`（原版行为：不同意就不能用）。
 *
 * 完整条款仍在「设置 → 关于与帮助 → 用户协议 / 隐私政策」（复用现有 ProtocolFragment 文案），
 * 门禁弹窗只放摘要 + 同意入口，避免首启就塞两屏法律文本。
 */
object ProtocolGate {

    /** 是否已同意（设置页/关于页也可以用它显示状态）。 */
    fun agreed(context: Context): Boolean = AppSettings.get(HomeK.PROTOCOL_AGREED)

    /**
     * 首启门禁。
     *
     * @return true 表示已弹出协议（本次被拦截），false 表示无需处理。调用方**不需要**提前 return。
     */
    fun ensure(activity: MainActivity): Boolean {
        if (agreed(activity)) return false
        AppLog.i("protocol", "首次启动：弹出用户协议门禁")
        show(activity)
        return true
    }

    /** 开发/测试或「恢复默认设置」后重新征得同意。 */
    fun reset(context: Context) {
        AppSettings.set(HomeK.PROTOCOL_AGREED, false)
    }

    private fun show(activity: MainActivity) {
        val ctx: Context = activity
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.settings_bg_dialog)
            clipToOutline = true
        }
        card.addView(TextView(ctx).apply {
            text = "欢迎使用嗅觉浏览器"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(ctx.dpF(20f), ctx.dpF(20f), ctx.dpF(20f), ctx.dpF(8f))
        })
        // 文本可能在小屏/大字号下超长：放进固定最大高度的 ScrollView，按钮始终可见。
        val body = TextView(ctx).apply {
            text = AGREEMENT
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setLineSpacing(ctx.dpF(3f).toFloat(), 1.35f)
            setPadding(ctx.dpF(20f), 0, ctx.dpF(20f), ctx.dpF(12f))
            setTextIsSelectable(true)
        }
        card.addView(ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = true
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply { weight = 1f })

        card.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.settings_divider))
        })

        var dialogRef: Dialog? = null
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ctx.resources.getDimensionPixelSize(R.dimen.settings_dialog_button_height)
            )
        }
        buttons.addView(dialogButton(ctx, "不同意", ContextCompat.getColor(ctx, R.color.settings_text_secondary)) {
            AppLog.i("protocol", "用户不同意协议，退出应用")
            dialogRef?.dismiss()
            activity.finish()
        })
        buttons.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.settings_divider))
        })
        buttons.addView(dialogButton(ctx, "同意并继续", ctx.accentTextColor()) {
            AppSettings.set(HomeK.PROTOCOL_AGREED, true)
            AppLog.i("protocol", "用户已同意协议")
            dialogRef?.dismiss()
        })
        card.addView(buttons)

        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(
            card,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        // 首启门禁：不能点外部消失，也不能在未同意时按返回键跳过（否则等于没有门禁）。
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnKeyListener { _, keyCode, _ ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                AppLog.i("protocol", "用户在协议门禁按返回键，退出应用")
                activity.finish()
                true
            } else {
                false
            }
        }
        dialog.show()
        dialog.window?.let { window ->
            window.setDimAmount(0.45f)
            val metrics = ctx.resources.displayMetrics
            val width = (metrics.widthPixels * 0.9f).toInt().coerceAtMost(ctx.dpF(460f))
            val height = (metrics.heightPixels * 0.72f).toInt()
            window.setLayout(width, height)
            window.setGravity(Gravity.CENTER)
        }
        dialogRef = dialog
    }

    private fun dialogButton(ctx: Context, label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(color)
            gravity = Gravity.CENTER
            isClickable = true
            background = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }

    /** 摘要文案：只列关键承诺，完整条款在「关于与帮助 → 用户协议 / 隐私政策」。 */
    private val AGREEMENT = """
        欢迎使用嗅觉浏览器。开始使用前，请阅读并同意以下内容：

        1. 本应用是本地浏览器工具，不提供任何内容源；你访问的网页内容由对应网站提供，请遵守该网站服务条款与当地法律法规。
        2. 本应用不上传浏览记录、书签与密钥。设置、历史、标签页保存在应用私有目录；AI 密钥与 WebDAV 密码经系统 Keystore 加密。
        3. 广告拦截、脚本注入只作用于你自己的设备与浏览会话。
        4. 备份文件默认保存在本机或你自行配置的 WebDAV 目录，不经过本应用的中转服务器。
        5. 权限只按功能申请：相机用于扫码；开启「允许网页获取位置」后才申请定位；
           默认关闭 WebRTC，开启后才可能申请摄像头/麦克风；通知用于下载进度与播放保活；
           投屏发现使用本地多播。网页请求通过你选择的 DNS/网络直接发出。
        6. 软件按「现状」提供，不对第三方页面的可用性作担保。

        点「同意并继续」表示你已阅读并同意《用户协议》与《隐私政策》（完整内容见「设置 → 关于与帮助」）。
        点「不同意」将退出应用。
    """.trimIndent()
}
