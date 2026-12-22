package cn.olfact.app.ui.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.browser.ImageViewerActivity
import cn.olfact.core.api.MediaItem
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.onAccentColor

/**
 * 嗅探结果预览弹层：视频抽一帧大图 + 中央播放按钮（点按即起播，带整页队列）；
 * 图片显示大图并可进入全屏查看（[ImageViewerActivity]）；音频显示内嵌封面。
 *
 * 预览只是「看一帧」：不在这里起播放器，不自动播放。画面加载失败时保留类别占位图标，
 * 仍可点「播放」或「详情」，不会因为抽帧失败挡住正常播放链路。
 */
object SnifferPreviewSheet {

    private var current: Sheet? = null

    fun dismiss() {
        current?.let { runCatching { it.dismiss() } }
        current = null
    }

    /**
     * @param playable 是否可起播（[SnifferUi.isPlayable]）
     * @param onPlay 点「播放」/播放角标时回调（弹层先关闭）
     * @param onDetail 点「详情」时回调（弹层先关闭）
     */
    fun show(
        activity: Activity,
        item: MediaItem,
        playable: Boolean = SnifferUi.isPlayable(item),
        onPlay: (() -> Unit)? = null,
        onDetail: (() -> Unit)? = null,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismiss()
        val ctx: Activity = activity
        val sheet = Sheet(ctx)
        current = sheet
        sheet.setOnDismissListener { if (current === sheet) current = null }
        val kind = SnifferUi.previewKind(item)

        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(18f), 0, ctx.dpF(18f), ctx.dpF(14f))
        }

        // 标题行：标题 + 关闭。
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(ctx).apply {
            text = SnifferUi.displayTitle(item)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val close = TextView(ctx).apply {
            text = "关闭"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            // 44dp 热区：原来只有 ~28dp 高、右侧没留白，单手很难点中（UI 复核）。
            gravity = Gravity.CENTER
            minimumWidth = ctx.dpF(56f)
            minimumHeight = ctx.dpF(44f)
            setPadding(ctx.dpF(10f), 0, ctx.dpF(4f), 0)
            isClickable = true
            isFocusable = true
            contentDescription = "关闭预览"
            setOnClickListener { dismiss() }
        }
        titleRow.addView(close, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = ctx.dpF(8f) })
        column.addView(titleRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(4f); bottomMargin = ctx.dpF(10f) })

        // 预览画面：16:9 深色圆角框。
        val screenWidth = ctx.resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val previewWidth = screenWidth - ctx.dpF(36f)
        val previewHeight = (previewWidth * 9 / 16).coerceIn(ctx.dpF(170f), ctx.dpF(300f))
        val frame = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(12f).toFloat()
                setColor(Color.parseColor("#14161A"))
            }
            clipToOutline = true
            isClickable = true
            isFocusable = true
            tag = "sniffer-preview-frame"
        }
        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(image, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val placeholder = ImageView(ctx).apply {
            setImageResource(placeholderIcon(kind))
            imageTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#66FFFFFF"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(ctx.dpF(20f), ctx.dpF(20f), ctx.dpF(20f), ctx.dpF(20f))
        }
        frame.addView(placeholder, FrameLayout.LayoutParams(
            ctx.dpF(72f), ctx.dpF(72f)
        ).apply { gravity = Gravity.CENTER })
        val loading = ProgressBar(ctx).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            visibility = View.VISIBLE
        }
        frame.addView(loading, FrameLayout.LayoutParams(
            ctx.dpF(28f), ctx.dpF(28f)
        ).apply { gravity = Gravity.CENTER })
        // 视频：中央播放角标（点按整块画面都可起播）。
        val playCircle = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#B3000000"))
                setStroke(ctx.dpF(1.5f).coerceAtLeast(1), Color.parseColor("#66FFFFFF"))
            }
            visibility = if (kind == SnifferUi.PreviewKind.VIDEO && playable) View.VISIBLE else View.GONE
            contentDescription = "播放视频"
            tag = "sniffer-preview-play"
        }
        playCircle.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_play)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        frame.addView(playCircle, FrameLayout.LayoutParams(
            ctx.dpF(56f), ctx.dpF(56f)
        ).apply { gravity = Gravity.CENTER })
        // 左下角类型角标。
        val badge = TextView(ctx).apply {
            text = SnifferUi.badgeText(item)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            setPadding(ctx.dpF(6f), ctx.dpF(2f), ctx.dpF(6f), ctx.dpF(2f))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(5f).toFloat()
                setColor(Color.parseColor("#B3000000"))
            }
        }
        frame.addView(badge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.START or Gravity.BOTTOM
            leftMargin = ctx.dpF(8f)
            bottomMargin = ctx.dpF(8f)
        })
        column.addView(frame, LinearLayout.LayoutParams(previewWidth, previewHeight))

        val status = TextView(ctx).apply {
            text = when (kind) {
                SnifferUi.PreviewKind.VIDEO -> if (playable) "视频画面预览 · 点按画面开始播放" else "视频画面预览 · 暂不可直接播放"
                SnifferUi.PreviewKind.IMAGE -> "点按画面全屏查看"
                SnifferUi.PreviewKind.AUDIO -> "音频封面预览"
                SnifferUi.PreviewKind.NONE -> "该资源不支持画面预览"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            includeFontPadding = false
            setPadding(ctx.dpF(2f), ctx.dpF(8f), ctx.dpF(2f), ctx.dpF(2f))
            tag = "sniffer-preview-status"
        }
        column.addView(status, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 元信息一行。
        column.addView(TextView(ctx).apply {
            text = SnifferUi.metaParts(item).joinToString(" · ")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            includeFontPadding = false
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(ctx.dpF(2f), ctx.dpF(4f), ctx.dpF(2f), 0)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 加载大图/抽帧：targetPx 按屏幕宽度，最多 960，避免大图占内存。
        val targetPx = previewWidth.coerceIn(320, 960)
        if (SnifferUi.hasThumbnail(item)) {
            SnifferThumbnailLoader.load(ctx, item, targetPx) { bitmap ->
                if (current !== sheet) return@load
                loading.visibility = View.GONE
                if (bitmap != null) {
                    image.setImageBitmap(bitmap)
                    placeholder.visibility = View.GONE
                    status.text = when (kind) {
                        SnifferUi.PreviewKind.VIDEO -> if (playable) "视频画面预览 · 点按画面开始播放" else "视频画面预览 · 暂不可直接播放"
                        SnifferUi.PreviewKind.IMAGE -> "点按画面全屏查看"
                        SnifferUi.PreviewKind.AUDIO -> "音频封面预览"
                        SnifferUi.PreviewKind.NONE -> "该资源不支持画面预览"
                    }
                } else {
                    placeholder.visibility = View.VISIBLE
                    status.text = when (kind) {
                        SnifferUi.PreviewKind.VIDEO -> "暂时获取不到视频画面，仍可点「播放」或「详情」"
                        SnifferUi.PreviewKind.IMAGE -> "图片预览加载失败，可点「全屏查看」重试"
                        SnifferUi.PreviewKind.AUDIO -> "没有可显示的封面，仍可播放"
                        SnifferUi.PreviewKind.NONE -> "该资源不支持画面预览"
                    }
                }
            }
        } else {
            loading.visibility = View.GONE
        }

        frame.setOnClickListener {
            when (kind) {
                SnifferUi.PreviewKind.VIDEO -> {
                    val cb = onPlay
                    if (playable && cb != null) {
                        dismiss()
                        cb.invoke()
                    } else {
                        // 不可播放时以前会「关掉弹层什么也不发生」，像卡死；给明确出口提示。
                        Nav.toast("该资源暂不可直接播放，可点「详情」查看地址")
                    }
                }
                SnifferUi.PreviewKind.IMAGE -> openFullImage(ctx, item)
                SnifferUi.PreviewKind.AUDIO -> {
                    val cb = onPlay
                    if (playable && cb != null) {
                        dismiss()
                        cb.invoke()
                    } else {
                        Nav.toast("该音频仅能下载，暂不支持在线播放")
                    }
                }
                SnifferUi.PreviewKind.NONE -> Nav.toast("该资源不支持画面预览")
            }
        }

        // 操作按钮。
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun addButton(label: String, primary: Boolean, onClick: () -> Unit) {
            actions.addView(TextView(ctx).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                isClickable = true
                isFocusable = true
                contentDescription = label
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
            }, LinearLayout.LayoutParams(0, ctx.dpF(42f), 1f).apply {
                if (actions.childCount > 0) marginStart = ctx.dpF(8f)
            })
        }
        when (kind) {
            SnifferUi.PreviewKind.VIDEO -> {
                if (playable && onPlay != null) {
                    addButton("播放", primary = true) {
                        val cb = onPlay
                        dismiss()
                        cb.invoke()
                    }
                    addButton("详情", primary = false) {
                        val cb = onDetail
                        dismiss()
                        cb?.invoke()
                    }
                } else {
                    addButton("详情", primary = true) {
                        val cb = onDetail
                        dismiss()
                        cb?.invoke()
                    }
                }
            }
            SnifferUi.PreviewKind.IMAGE -> {
                addButton("全屏查看", primary = true) { openFullImage(ctx, item) }
                addButton("详情", primary = false) {
                    val cb = onDetail
                    dismiss()
                    cb?.invoke()
                }
            }
            else -> {
                if (playable && onPlay != null) {
                    addButton("播放", primary = true) {
                        val cb = onPlay
                        dismiss()
                        cb.invoke()
                    }
                }
                addButton("详情", primary = !playable) {
                    val cb = onDetail
                    dismiss()
                    cb?.invoke()
                }
            }
        }
        column.addView(actions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ctx.dpF(12f) })

        sheet.add(column)
        sheet.show()
    }

    private fun openFullImage(activity: Activity, item: MediaItem) {
        dismiss()
        val intent = ImageViewerActivity.newIntent(activity, item.url, item.pageUrl)
        runCatching { activity.startActivity(intent) }
    }

    private fun placeholderIcon(kind: SnifferUi.PreviewKind): Int = when (kind) {
        SnifferUi.PreviewKind.VIDEO -> R.drawable.mj_ic_play
        SnifferUi.PreviewKind.IMAGE -> R.drawable.mj_ic_image_down
        SnifferUi.PreviewKind.AUDIO -> R.drawable.mj_ic_globe
        SnifferUi.PreviewKind.NONE -> R.drawable.mj_ic_globe
    }
}
