package cn.olfact.app.ui.browser

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.R
import cn.olfact.core.uikit.applySheetCardMargins
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.roundedBg
import cn.olfact.core.uikit.sheetCard
import cn.olfact.web.browser.NetworkLogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 网络日志列表：白卡条目（8dp 圆角、左右 5dp、上 6dp、卡内 5dp）。
 *
 * 只负责渲染；数据来自 [cn.olfact.web.browser.WebRequestLog] 快照（旧的
 * `NetworkLogActivity` 与新的面板页共用同一份数据层，不改网络采样）。
 *
 * 条目内容对齐旧页：方法标签 / 资源类型标签 / 状态（含「已拦截」）/ 时间、
 * 单行 14sp URL、拦截处理耗时。
 */
class NetworkLogListAdapter(
    private val onCopyUrl: (NetworkLogEntry) -> Unit,
    private val onCopyDetail: (NetworkLogEntry) -> Unit
) : RecyclerView.Adapter<NetworkLogListAdapter.Holder>() {

    private val items = mutableListOf<NetworkLogEntry>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun submit(newItems: List<NetworkLogEntry>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        buildRow(parent.context)

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    /**
     * 公开可见性：它是 [RecyclerView.Adapter] 的类型实参，不能是 private。
     * 视图引用直接作为构造参数传入，避免再暴露一个 private 的中间壳类。
     */
    class Holder(
        val card: LinearLayout,
        private val methodTag: TextView,
        private val kindTag: TextView,
        private val statusTag: TextView,
        private val time: TextView,
        private val url: TextView,
        private val meta: TextView,
        private val timeFormat: SimpleDateFormat,
        private val onCopyUrl: (NetworkLogEntry) -> Unit,
        private val onCopyDetail: (NetworkLogEntry) -> Unit
    ) : RecyclerView.ViewHolder(card) {

        fun bind(entry: NetworkLogEntry) {
            val ctx = card.context
            methodTag.text = entry.method.uppercase()
            methodTag.setTextColor(
                if (entry.method.equals("GET", true)) ContextCompat.getColor(ctx, R.color.text_secondary) else ctx.accentColor()
            )
            kindTag.text = entry.kind.label
            kindTag.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))

            val statusText = when {
                entry.blocked -> "已拦截"
                entry.status > 0 -> entry.status.toString()
                else -> ""
            }
            statusTag.text = statusText
            statusTag.visibility = if (statusText.isEmpty()) View.GONE else View.VISIBLE
            statusTag.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (entry.blocked || entry.status >= 400) R.color.danger else R.color.text_secondary
                )
            )

            time.text = timeFormat.format(Date(entry.atMillis))
            url.text = entry.url
            meta.text = "拦截处理 ${entry.elapsedMs}ms"

            card.setOnClickListener { onCopyUrl(entry) }
            card.setOnLongClickListener {
                onCopyDetail(entry)
                true
            }
        }
    }

    private fun buildRow(ctx: Context): Holder {
        val card = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(5f), ctx.dpF(5f), ctx.dpF(5f), ctx.dpF(5f))
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            )
        }
        // 原版 item_*：上 6dp / 左右 5dp 外边距（8dp 圆角白卡由 sheetCard 提供）。
        card.applySheetCardMargins(ctx)

        val line = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val methodTag = tag(ctx)
        val kindTag = tag(ctx)
        val statusTag = tag(ctx)
        line.addView(methodTag, tagParams(ctx))
        line.addView(kindTag, tagParams(ctx))
        line.addView(statusTag, tagParams(ctx))
        line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        val time = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_hint))
            includeFontPadding = false
        }
        line.addView(
            time,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            line,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // 单行 URL：14sp，长了中间段省略号（保留域名与结尾，排查时更好认）。
        val url = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 1
            // 中间省略：排查时最需要看的「文件名 / ?id=…&sign=…」结尾以前被 END 全切掉。
            ellipsize = TextUtils.TruncateAt.MIDDLE
            includeFontPadding = false
            setPadding(0, ctx.dpF(3f), 0, 0)
        }
        card.addView(
            url,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val meta = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_hint))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, ctx.dpF(2f), 0, 0)
        }
        card.addView(
            meta,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return Holder(
            card, methodTag, kindTag, statusTag, time, url, meta,
            timeFormat, onCopyUrl, onCopyDetail
        )
    }

    /** 10sp 小标签：4dp 圆角、浅灰底（与旧页一致，方便一眼分辨方法与类型）。 */
    private fun tag(ctx: Context): TextView = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(ctx.dpF(5f), ctx.dpF(1f), ctx.dpF(5f), ctx.dpF(1f))
        background = roundedBg(ContextCompat.getColor(ctx, R.color.soft), ctx.dpF(4f).toFloat())
    }

    private fun tagParams(ctx: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = ctx.dpF(4f) }
}
