package cn.olfact.app.ui.player

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.MediaItem
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.onAccentColor

/**
 * 资源详情底部弹层：完整地址、分类/类型/大小/时长/来源页/发现方式、请求头（脱敏）与操作按钮。
 *
 * 操作：预览（可预览资源）/ 复制链接 / 复制为 cURL（用户主动触发，才把完整请求头写入剪贴板）/
 * 下载 / 播放。
 * 下载与播放通过回调交给 [SnifferFragment]（播放要带整页队列）；复制在弹层内完成并关闭。
 *
 * 用 [Sheet]（Dialog）而不是 Fragment：生命周期短、不参与返回栈；关闭即释放。
 */
object SnifferDetailSheet {

    private var current: Sheet? = null

    fun dismiss() {
        current?.let { runCatching { it.dismiss() } }
        current = null
    }

    /**
     * 展示详情。
     *
     * @param playable 是否可直接起播（[SnifferUi.isPlayable]）
     * @param onPlay 点「播放」时回调（弹层先关闭）
     * @param onDownload 点「下载」时回调（弹层先关闭）
     * @param onPreview 点「预览」时回调（弹层先关闭）；为 null 时不显示预览按钮
     */
    fun show(
        activity: Activity,
        item: MediaItem,
        playable: Boolean = SnifferUi.isPlayable(item),
        onPlay: (() -> Unit)? = null,
        onDownload: (() -> Unit)? = null,
        onPreview: (() -> Unit)? = null,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismiss()
        val ctx: Context = activity
        val sheet = Sheet(ctx)
        current = sheet
        sheet.setOnDismissListener { if (current === sheet) current = null }

        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(20f), 0, ctx.dpF(20f), ctx.dpF(14f))
        }

        column.addView(TextView(ctx).apply {
            text = SnifferUi.displayTitle(item)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        })

        // 完整地址：等宽、可长按选中复制（不自动复制）。
        column.addView(TextView(ctx).apply {
            text = item.url
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            typeface = Typeface.MONOSPACE
            includeFontPadding = false
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.25f)
            setPadding(ctx.dpF(10f), ctx.dpF(8f), ctx.dpF(10f), ctx.dpF(8f))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(8f).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.card))
            }
            tag = "sniffer-detail-url"
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(8f) })

        // 元信息表。
        val meta = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(10f), ctx.dpF(8f), ctx.dpF(10f), ctx.dpF(8f))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(8f).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.card))
            }
        }
        val category = SnifferUi.categoryOf(item)
        addInfoRow(ctx, meta, "类别", category.label)
        addInfoRow(ctx, meta, "类型", typeLabel(item))
        addInfoRow(ctx, meta, "扩展名", SnifferUi.extOf(item).uppercase(java.util.Locale.ROOT).ifEmpty { "未知" })
        addInfoRow(ctx, meta, "MIME", SnifferUi.mimeOf(item).ifEmpty { "未知" })
        addInfoRow(ctx, meta, "大小", SnifferUi.formatSize(item.contentLength).ifEmpty { "未知" })
        addInfoRow(ctx, meta, "时长", SnifferUi.formatDuration(item.durationMs).ifEmpty { "未知" })
        addInfoRow(ctx, meta, "加密", if (item.isEncrypted) "是（AES-128 等）" else "否")
        addInfoRow(ctx, meta, "发现方式", SnifferUi.detectedByLabel(item))
        item.extras["status"]?.takeIf { it.isNotBlank() }?.let { addInfoRow(ctx, meta, "状态码", it) }
        item.extras["frame"]?.takeIf { it.isNotBlank() }?.let {
            addInfoRow(ctx, meta, "所在框架", if (it == "top") "主文档" else "子框架（iframe）")
        }
        item.extras["domKind"]?.takeIf { it.isNotBlank() }?.let { addInfoRow(ctx, meta, "页面元素", it) }
        if (SnifferUi.isBlobStream(item)) addInfoRow(ctx, meta, "说明", "blob / MediaSource 流，无法直接下载")
        item.pageUrl?.takeIf { it.isNotBlank() }?.let { addInfoRow(ctx, meta, "来源页", it, selectable = true) }
        item.pageTitle?.takeIf { it.isNotBlank() }?.let { addInfoRow(ctx, meta, "页面标题", it) }
        column.addView(meta, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(8f) })

        // 请求头（脱敏展示）。
        val headerTitle = TextView(ctx).apply {
            text = if (item.headers.isEmpty()) "请求头" else "请求头（${item.headers.size}）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }
        column.addView(headerTitle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(12f) })

        if (item.headers.isEmpty()) {
            column.addView(TextView(ctx).apply {
                text = "未捕获请求头。最近嗅探只保存地址与分类信息，不保存 Cookie 等凭据；" +
                    "下载时按当前浏览会话补全。"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                includeFontPadding = false
                setLineSpacing(0f, 1.3f)
                setPadding(0, ctx.dpF(4f), 0, 0)
            })
        } else {
            val headersBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dpF(10f), ctx.dpF(6f), ctx.dpF(10f), ctx.dpF(6f))
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dpF(8f).toFloat()
                    setColor(ContextCompat.getColor(ctx, R.color.card))
                }
            }
            for ((name, value) in SnifferUi.maskedHeaders(item)) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, ctx.dpF(3f), 0, ctx.dpF(3f))
                }
                row.addView(TextView(ctx).apply {
                    text = name
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    typeface = Typeface.MONOSPACE
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { width = ctx.dpF(96f) })
                row.addView(TextView(ctx).apply {
                    text = value
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    typeface = Typeface.MONOSPACE
                    includeFontPadding = false
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                headersBox.addView(row)
            }
            column.addView(headersBox, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dpF(6f) })
        }
        column.addView(TextView(ctx).apply {
            text = "Cookie / Authorization 等敏感头已隐藏，复制为 cURL 时会包含完整值。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            includeFontPadding = false
            setPadding(0, ctx.dpF(5f), 0, 0)
        })

        // 操作按钮：两行两列。
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun addActionRow(left: Pair<String, () -> Unit>, right: Pair<String, () -> Unit>?) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            row.addView(actionButton(ctx, left.first, primary = false, onClick = left.second),
                LinearLayout.LayoutParams(0, ctx.dpF(44f), 1f).apply {
                    marginEnd = if (right != null) ctx.dpF(8f) else 0
                })
            if (right != null) {
                row.addView(actionButton(ctx, right.first, primary = true, onClick = right.second),
                    LinearLayout.LayoutParams(0, ctx.dpF(44f), 1f))
            }
            actions.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dpF(8f) })
        }

        val copyLink = {
            copyToClipboard(ctx, item.url, "已复制媒体地址")
            dismiss()
        }
        val copyCurl = {
            copyToClipboard(ctx, SnifferUi.curlCommand(item), "已复制 cURL 命令（含请求头）")
            dismiss()
        }
        val download = {
            val blob = SnifferUi.isBlobStream(item)
            val cb = onDownload
            dismiss()
            if (blob) {
                Nav.toast("blob 流无法直接下载，请使用播放器/录屏")
            } else if (cb != null) {
                cb()
            } else if (enqueueSniffedDownload(item)) {
                Nav.toast("已加入下载队列")
            } else {
                Nav.toast(
                    if (item.type == cn.olfact.core.api.MediaType.DASH || item.url.contains(".mpd", true))
                        "DASH 暂不支持下载，请播放或复制链接"
                    else "下载模块尚未就绪"
                )
            }
        }
        val play = {
            val cb = onPlay
            dismiss()
            if (cb != null) cb()
        }
        val preview = {
            val cb = onPreview
            dismiss()
            if (cb != null) cb()
        }

        if (playable && onPlay != null) {
            if (onPreview != null) {
                addActionRow("预览" to preview, "播放" to play)
                addActionRow("复制链接" to copyLink, "复制为 cURL" to copyCurl)
                addActionRow("下载" to download, null)
            } else {
                addActionRow("复制链接" to copyLink, "播放" to play)
                addActionRow("下载" to download, "复制为 cURL" to copyCurl)
            }
        } else if (playable) {
            if (onPreview != null) {
                addActionRow("预览" to preview, "复制链接" to copyLink)
                addActionRow("下载" to download, "复制为 cURL" to copyCurl)
            } else {
                addActionRow("复制链接" to copyLink, "复制为 cURL" to copyCurl)
                addActionRow("下载" to download, null)
            }
        } else {
            if (onPreview != null) {
                addActionRow("预览" to preview, "下载" to download)
                addActionRow("复制链接" to copyLink, "复制为 cURL" to copyCurl)
            } else {
                addActionRow("复制链接" to copyLink, "复制为 cURL" to copyCurl)
                addActionRow("下载" to download, null)
            }
        }
        column.addView(actions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(4f) })

        val scroll = CappedScrollView(ctx).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(column, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        sheet.add(scroll)
        sheet.show()
    }

    private fun typeLabel(item: MediaItem): String = when (item.type) {
        cn.olfact.core.api.MediaType.HLS -> "HLS（m3u8）"
        cn.olfact.core.api.MediaType.DASH -> "DASH（mpd）"
        cn.olfact.core.api.MediaType.MP4 -> "渐进式视频"
        cn.olfact.core.api.MediaType.AUDIO -> "音频"
        cn.olfact.core.api.MediaType.OTHER -> "其他资源（不可直接播放）"
    }

    private fun addInfoRow(
        ctx: Context,
        parent: LinearLayout,
        label: String,
        value: String,
        selectable: Boolean = false,
    ) {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dpF(3f), 0, ctx.dpF(3f))
        }
        row.addView(TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            includeFontPadding = false
        }, LinearLayout.LayoutParams(ctx.dpF(66f), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(ctx).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            includeFontPadding = false
            if (selectable) {
                setTextIsSelectable(true)
                typeface = Typeface.MONOSPACE
            }
            setLineSpacing(0f, 1.2f)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(row)
    }

    private fun actionButton(ctx: Context, label: String, primary: Boolean, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            isClickable = true
            isFocusable = true
            if (primary) {
                setTextColor(ctx.onAccentColor())
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dpF(10f).toFloat()
                    setColor(ctx.accentColor())
                }
            } else {
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dpF(10f).toFloat()
                    setColor(ContextCompat.getColor(ctx, R.color.card))
                    setStroke(1, ContextCompat.getColor(ctx, R.color.divider))
                }
            }
            setOnClickListener { onClick() }
        }

    private fun copyToClipboard(ctx: Context, text: String, hint: String) {
        val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (manager == null) {
            Nav.toast("无法访问剪贴板")
            return
        }
        manager.setPrimaryClip(ClipData.newPlainText("sniffer", text))
        Nav.toast(hint)
    }

    /** 弹层内容可滚动，但最高不超过屏幕的 68%，保证按钮不会被挤出屏幕。 */
    private class CappedScrollView(context: Context) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = (resources.displayMetrics.heightPixels * 0.68f).toInt()
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
            )
        }
    }
}
