package cn.olfact.app.ui.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.ai.AiProvider
import cn.olfact.ai.ChatMessage
import cn.olfact.ai.ChatParams
import cn.olfact.ai.assistant.AssistantConversation
import cn.olfact.ai.assistant.AssistantPageSummary
import cn.olfact.ai.assistant.AssistantSession
import cn.olfact.ai.assistant.AssistantSessionSnapshot
import cn.olfact.ai.assistant.AssistantSessionTurn
import cn.olfact.ai.summarize.Article
import cn.olfact.ai.summarize.Prompts
import cn.olfact.ai.summarize.ReadabilityExtractor
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.nav.ChromeAware
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.settings.pages.AiFragment
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.uikit.colorOf
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.roundedBg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** 相同问题也可能对应不同卡片，按对象身份区分。 */
internal class AssistantTurn(val prompt: String, var answer: String? = null)

internal fun List<AssistantTurn>.historyBefore(target: AssistantTurn): List<ChatMessage> = buildList {
    for (turn in this@historyBefore) {
        if (turn === target) break
        val answer = turn.answer ?: continue
        add(ChatMessage.user(turn.prompt))
        add(ChatMessage.assistant(answer))
    }
}

/**
 * 会话式 AI 助手（Fragment）。
 *
 * 为什么用 Fragment 而不是 [AiSheet] 那种底部弹层：
 * 多轮追问是一个「页面」——需要完整高度、返回栈、输入法 resize（Activity 已 adjustResize）、
 * 以及 View 重建后仍能保留会话；一次性结果才适合弹层，会话不适合。
 *
 * 交互参考本地 Via 7.6.1 的 AI 面板（Lv90）：顶部「返回/主题 + 标题 + 更多」，
 * 消息列表（助手消息带角色标签、正文可选择复制），底部输入框 + 发送/停止按钮，
 * 发送键在流式输出中切换成停止键（ic_send ↔ ic_stop）。
 *
 * 长文总结：正文超过 [AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS]（6000）字时，
 * 首轮不再把截断后的正文直接发给模型，而是走 [LongSummaryController]（`WebSummarizer`
 * 分块 map-reduce）；短文本/翻译/追问仍是原来的单轮流式请求。
 */
class AiAssistantFragment : Fragment(), ChromeAware {

    override val showsBottomBar: Boolean get() = false
    override val barTitle: String? get() = "AI 助手"

    private val mode: AiMode
        get() = runCatching { AiMode.valueOf(requireArguments().getString(ARG_MODE) ?: AiMode.CHAT.name) }
            .getOrDefault(AiMode.CHAT)

    private val seedText: String?
        get() = requireArguments().getString(ARG_SEED)

    /** 已读取的入口正文快照（进程内持有，见 [AiPageContextHolder]）。 */
    private var cachedPresetContext: String? = null
    private var presetContextRead = false

    /**
     * 长文分块摘要完成后的「页面摘要上下文」：后续 CHAT 追问优先注入它（而不是原正文前 6000 字）。
     * 只有 [longSummary] 走完分块摘要才写入；短文本/翻译/划词不碰它。
     * 带原页面标题与地址，地址与当前标签页不一致时自动退回原来的正文逻辑。
     */
    private var pageSummary: AssistantPageSummary? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 立刻取走入口正文：holder 是单槽，若本会话先停留在空态、用户随后又开了另一个会话，
        // 晚读会把「别的页」的正文当成自己的上下文（发版复核）。
        if (arguments?.getBoolean(ARG_CONTEXT_IN_MEMORY) == true) {
            cachedPresetContext = AiPageContextHolder.take()
            presetContextRead = true
        }
    }

    /**
     * 打开会话前从当前页抓到的正文快照（会话页替换浏览器页后 ActiveSurface 会被清空）。
     *
     * 新入口把正文放在 [AiPageContextHolder]（不进 Bundle）；老入口/直接调用仍可传 arguments。
     * 只读一次并缓存：View 重建、`hasSelectionContext` 与 `loadContext` 拿到的必须是同一份。
     */
    private val presetContext: String?
        get() {
            if (!presetContextRead) {
                presetContextRead = true
                cachedPresetContext = if (arguments?.getBoolean(ARG_CONTEXT_IN_MEMORY) == true) {
                    AiPageContextHolder.take()
                } else {
                    arguments?.getString(ARG_PAGE_CONTEXT)
                }
            }
            return cachedPresetContext
        }

    private lateinit var messagesColumn: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var emptyColumn: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var emptyAction: TextView
    private lateinit var input: EditText
    private lateinit var send: ImageView
    private lateinit var providerChip: TextView
    private lateinit var contextHint: TextView

    /** 按提问而非完成顺序记录；重试只写回原来的轮次。 */
    private val savedTurns = mutableListOf<AssistantTurn>()

    private val handler = Handler(Looper.getMainLooper())

    private var job: Job? = null
    private var streamingCard: AssistantCard? = null
    private var lastAttempt: Attempt? = null
    private var followScroll = true
    /** 只准备、未发送的入口任务。配置保存、View 重建和恢复旧会话都不能替用户发送它。 */
    private var pendingTask: AiPendingTask? = null

    /** 每次请求/清空都会自增；旧协程收尾时据此避免覆盖新会话的状态。 */
    private var requestToken = 0

    /** 长文分块摘要（摘要入口 + 正文超过 6000 字时才使用）。 */
    private val longSummary = LongSummaryController()

    private class Attempt(
        val task: AiMode,
        val turn: AssistantTurn,
    ) {
        val prompt get() = turn.prompt
        /** 读取到的页面正文/选中文本；重试时复用，不重新抓页面。 */
        var context: String? = null
    }

    private class AssistantCard(
        val row: LinearLayout,
        val body: TextView,
        val state: TextView,
        val actions: LinearLayout,
    ) {
        val text = StringBuilder()
        var flushPending = false
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colorOf(R.color.page_bg))
            layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        root.addView(buildHeader())
        root.addView(
            buildMessageArea(),
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f),
        )
        root.addView(buildContextHint())
        root.addView(buildQuickActions())
        root.addView(buildInputBar())
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val stateTurns = savedInstanceState?.getStringArrayList(KEY_TURNS)
        if (!stateTurns.isNullOrEmpty()) {
            // 配置变更/后台回收：saved state 里有中断卡片等即时状态，优先用它；摘要上下文从本地快照恢复。
            pageSummary = AiSessionStore.load(requireContext()).summary
            restoreTurns(savedInstanceState)
        } else {
            // 返回后重新进入、没有即时状态或上次会话还没有消息：从本地快照恢复最近 N 轮与摘要上下文。
            restorePersistedSession()
        }
        prepareInitialInput(savedInstanceState)
        updateProviderChip()
        updateEmptyState()
        updateContextHint()
        updateSendButton()
    }

    override fun onResume() {
        super.onResume()
        updateProviderChip()
        updateEmptyState()
        updateContextHint()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 正在流式输出的回答也要进 savedState：Activity 被系统重建（不保留活动 / 后台回收 /
        // 改系统字号）时协程会被 onDestroyView 取消，收尾写 savedTurns 已经晚于这里（AUD-04）。
        streamingCard?.let { card ->
            outState.putString(KEY_INTERRUPTED_PROMPT, lastAttempt?.prompt)
            outState.putString(KEY_INTERRUPTED_TASK, lastAttempt?.task?.name)
            outState.putString(KEY_INTERRUPTED_TEXT, card.text.toString().take(MAX_SAVED_PARTIAL_CHARS))
        }
        outState.putString(KEY_PENDING_TASK, pendingTask?.mode?.name)
        if (::input.isInitialized) outState.putString(KEY_INPUT_DRAFT, input.text?.toString().orEmpty())
        if (savedTurns.isEmpty()) return
        // 会话历史也有上限：长对话 + 长回答全塞进 saved state 同样会撑爆 Binder 事务。
        // 只保留最近的轮次（旧轮次仍留在内存 history 里，仅「重建恢复」时不回显）。
        val encoded = buildList {
            for (turn in savedTurns) {
                add(TURN_USER + TURN_SEPARATOR + turn.prompt)
                turn.answer?.let { add(TURN_ASSISTANT + TURN_SEPARATOR + it) }
                if (streamingCard != null && turn === lastAttempt?.turn) add(TURN_INTERRUPTED + TURN_SEPARATOR)
            }
        }
        outState.putStringArrayList(KEY_TURNS, ArrayList(takeTailWithin(encoded, MAX_SAVED_TURNS_CHARS)))
    }

    override fun onDestroyView() {
        handler.removeCallbacksAndMessages(null)
        job?.cancel()
        job = null
        streamingCard = null
        super.onDestroyView()
    }

    /**
     * 从末尾往回取，累计字符数不超过 [maxChars]：保证最近的对话优先被恢复。
     * 至少保留最后一条（哪怕它自己就超限），否则重建后会出现「有问无答」的半个会话。
     */
    private fun takeTailWithin(entries: List<String>, maxChars: Int): List<String> {
        if (entries.isEmpty()) return entries
        val kept = ArrayDeque<String>()
        var total = 0
        for (index in entries.indices.reversed()) {
            val entry = entries[index]
            if (kept.isNotEmpty() && total + entry.length > maxChars) break
            kept.addFirst(entry)
            total += entry.length
        }
        // 截断可能留下「没有提问的 AI 回答」：恢复出来是孤立气泡，history 也可能以 assistant
        // 开头（部分 OpenAI 兼容端会 400）。丢掉开头的孤立回答，保证从 USER 开始。
        while (kept.isNotEmpty() && kept.first().substringBefore(TURN_SEPARATOR) != TURN_USER) {
            kept.removeFirst()
        }
        return kept.toList()
    }

    // ------------------------------------------------------------------ 视图搭建

    /**
     * 在 `apply {}` 的 View receiver 里也能取色：成员函数优先于 Context 扩展。
     * View 已销毁时（协程收尾晚于 onDestroyView）退化为透明，避免 requireContext() 崩溃。
     */
    private fun colorOf(id: Int): Int = context?.colorOf(id) ?: android.graphics.Color.TRANSPARENT

    private fun buildHeader(): View {
        val ctx = requireContext()
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(4f), ctx.dpF(6f), ctx.dpF(8f), ctx.dpF(6f))
        }
        val close = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(colorOf(R.color.text_primary))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f))
            layoutParams = LinearLayout.LayoutParams(ctx.dpF(48f), ctx.dpF(48f))
            contentDescription = "关闭"
            setOnClickListener { Nav.pop() }
        }
        val title = TextView(ctx).apply {
            text = "AI 助手"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(colorOf(R.color.text_primary))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(ctx.dpF(4f), 0, ctx.dpF(8f), 0)
        }
        providerChip = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(colorOf(R.color.text_secondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.34f).toInt()
            setPadding(ctx.dpF(10f), ctx.dpF(5f), ctx.dpF(10f), ctx.dpF(5f))
            background = roundedBg(colorOf(R.color.soft), 12f)
            isClickable = true
            isFocusable = true
            setOnClickListener { chooseProvider() }
        }
        val clear = TextView(ctx).apply {
            text = "清空"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(colorOf(R.color.text_secondary))
            setPadding(ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f))
            setOnClickListener { clearConversation() }
        }
        header.addView(close)
        header.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(providerChip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginEnd = ctx.dpF(4f)
        })
        header.addView(clear)
        // Via AI 面板右上角「更多」：新主题 / 复制全部 / 导出会话。
        val more = ImageView(ctx).apply {
            setImageResource(cn.olfact.core.R.drawable.uikit_ic_more)
            imageTintList = ColorStateList.valueOf(colorOf(R.color.text_primary))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f))
            layoutParams = LinearLayout.LayoutParams(ctx.dpF(44f), ctx.dpF(44f))
            contentDescription = "更多"
            setOnClickListener { showMoreMenu(it) }
        }
        header.addView(more)
        return header
    }

    /** Via 式「更多」：新主题、复制全部、导出会话（复制成可粘贴的纯文本）。 */
    private fun showMoreMenu(anchor: View) {
        val labels = mutableListOf("新主题")
        if (savedTurns.isNotEmpty()) {
            labels += "复制全部"
            labels += "导出会话"
        }
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, labels) { index ->
            when (labels.getOrNull(index)) {
                "新主题" -> {
                    if (isStreaming()) {
                        Nav.toast("正在回答，先停止或等这一轮结束")
                    } else {
                        clearConversation()
                    }
                }
                "复制全部" -> copy(exportConversationText())
                "导出会话" -> exportConversation()
            }
        }
    }

    /** 把会话整理成「用户 / AI」交替的纯文本，供复制与导出共用。 */
    private fun exportConversationText(): String = buildString {
        savedTurns.forEach { turn ->
            append("用户：").append(turn.prompt.trim()).append("\n\n")
            turn.answer?.takeIf { it.isNotBlank() }?.let {
                append("AI：").append(it.trim()).append("\n\n")
            }
        }
    }.trim()

    /** 导出会话：走系统分享面板（ACTION_SEND），与浏览器其它「分享」入口一致。 */
    private fun exportConversation() {
        val text = exportConversationText()
        if (text.isBlank()) {
            Nav.toast("当前会话没有可导出的内容")
            return
        }
        val activity = activity ?: return
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_SUBJECT, "AI 会话")
            putExtra(android.content.Intent.EXTRA_TEXT, text)
        }
        runCatching { activity.startActivity(android.content.Intent.createChooser(send, "导出 AI 会话")) }
            .onFailure { Nav.toast("没有可用的分享应用") }
    }

    private fun buildMessageArea(): View {
        val ctx = requireContext()
        messagesColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(12f), ctx.dpF(8f), ctx.dpF(12f), ctx.dpF(8f))
        }
        emptyColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.dpF(24f), ctx.dpF(40f), ctx.dpF(24f), ctx.dpF(24f))
        }
        val icon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_ai)
            imageTintList = ColorStateList.valueOf(colorOf(R.color.text_hint))
            alpha = 0.55f
            layoutParams = LinearLayout.LayoutParams(ctx.dpF(56f), ctx.dpF(56f))
        }
        emptyText = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(colorOf(R.color.text_secondary))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
            setPadding(ctx.dpF(8f), ctx.dpF(12f), ctx.dpF(8f), 0)
        }
        emptyAction = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ctx.accentTextColor())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(ctx.dpF(12f), ctx.dpF(10f), ctx.dpF(12f), ctx.dpF(10f))
            visibility = View.GONE
        }
        emptyColumn.addView(icon)
        emptyColumn.addView(emptyText)
        emptyColumn.addView(emptyAction)
        messagesColumn.addView(emptyColumn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        scroll = ScrollView(ctx).apply {
            isFillViewport = true
            clipToPadding = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            setOnScrollChangeListener { _, _, _, _, _ -> followScroll = isNearBottom() }
            addView(messagesColumn, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        return scroll
    }

    private fun buildQuickActions(): View {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpF(12f), ctx.dpF(4f), ctx.dpF(12f), ctx.dpF(4f))
        }
        row.addView(quickChip("总结本页") { runQuickAction(AiMode.SUMMARY) })
        row.addView(quickChip("翻译本页") { runQuickAction(AiMode.TRANSLATE_PAGE) })
        row.addView(quickChip("翻译选中") { runQuickAction(AiMode.TRANSLATE_SELECTION) })
        row.addView(quickChip("新对话") { clearConversation() })
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    /**
     * 追问上下文提示（消息区与快捷动作之间的一行小字）：
     * 长文摘要完成后明确告诉用户「后续追问优先依据本页摘要」，没有摘要时说明用的是正文
     * 前 6000 字（或选区），避免用户误以为模型看到了整篇长文。没有页面上下文时不占位。
     */
    private fun buildContextHint(): View {
        val ctx = requireContext()
        contextHint = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(colorOf(R.color.text_secondary))
            setLineSpacing(0f, 1.25f)
            setPadding(ctx.dpF(14f), ctx.dpF(2f), ctx.dpF(14f), ctx.dpF(2f))
            visibility = View.GONE
        }
        return contextHint
    }

    /**
     * 刷新上下文提示：
     * - 划词会话：选区文本；
     * - 有属于当前页的长文摘要：摘要（后续追问优先用它）；
     * - 其余有入口正文快照：当前网页正文（最多 6000 字，与原逻辑一致）；
     * - 什么都没有（纯对话且页面没抓到正文）：隐藏。
     */
    private fun updateContextHint() {
        if (!::contextHint.isInitialized) return
        val summary = activePageSummary()
        val text = when {
            mode == AiMode.TRANSLATE_SELECTION ->
                "追问上下文：选中的文字"

            summary != null ->
                "追问上下文：本页长文摘要（约 ${summary.summary.trim().length} 字，优先于正文前 6000 字）"

            !presetContext.isNullOrBlank() ->
                "追问上下文：当前网页正文（最多 ${AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS} 字）"

            else -> ""
        }
        contextHint.text = text
        contextHint.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun quickChip(label: String, onClick: () -> Unit): TextView {
        val ctx = requireContext()
        return TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(colorOf(R.color.text_primary))
            // 44dp 热区：这些 chip 在横向滚动条里，30dp 高很容易点空或误滑。
            minimumHeight = ctx.dpF(44f)
            gravity = Gravity.CENTER
            setPadding(ctx.dpF(14f), 0, ctx.dpF(14f), 0)
            background = roundedBg(colorOf(R.color.card), 14f, colorOf(R.color.divider), 1f)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = ctx.dpF(8f)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildInputBar(): View {
        val ctx = requireContext()
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(12f), ctx.dpF(6f), ctx.dpF(12f), ctx.dpF(12f))
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(colorOf(R.color.card), 20f, colorOf(R.color.divider), 1f)
            setPadding(ctx.dpF(14f), ctx.dpF(4f), ctx.dpF(4f), ctx.dpF(4f))
        }
        input = EditText(ctx).apply {
            hint = "追问当前网页…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(colorOf(R.color.text_primary))
            setHintTextColor(colorOf(R.color.text_hint))
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
            minLines = 1
            gravity = Gravity.TOP or Gravity.START
            setPadding(0, ctx.dpF(8f), 0, ctx.dpF(8f))
            setOnFocusChangeListener { _, _ -> }
        }
        send = ImageView(ctx).apply {
            setPadding(ctx.dpF(8f), ctx.dpF(8f), ctx.dpF(8f), ctx.dpF(8f))
            layoutParams = LinearLayout.LayoutParams(ctx.dpF(40f), ctx.dpF(40f))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener {
                if (isStreaming()) stopRequest() else sendInput()
            }
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateSendButton()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        box.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(send)
        bar.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return bar
    }

    // ------------------------------------------------------------------ 空态 / 供应商 chip

    private fun updateProviderChip() {
        val activity = activity as? ComponentActivity ?: return
        val provider = AiActions.currentProvider(activity)
        providerChip.text = provider?.let { "${it.name} · ${it.model}" } ?: "未配置供应商"
        providerChip.setTextColor(
            colorOf(if (provider == null) R.color.danger else R.color.text_secondary)
        )
    }

    private fun updateEmptyState() {
        val host = activity as? ComponentActivity
        val hasProvider = host?.let { AiActions.currentProvider(it) } != null
        if (savedTurns.isNotEmpty()) {
            emptyColumn.visibility = View.GONE
            return
        }
        emptyColumn.visibility = View.VISIBLE
        emptyText.text = when {
            !hasProvider -> "还没有可用的 AI 供应商。\n先添加一个兼容 OpenAI 的供应商与 Key，再回来对话。"
            pendingTask != null ->
                "已准备好「${pendingTask!!.prompt}」。\n点击「${pendingTask!!.actionLabel}」或右下角发送后才会请求 AI。"
            else -> "总结本页、翻译正文，或直接追问当前网页。\n回答会保留在这个会话里，可以继续追问。"
        }
        val canStart = hasProvider && pendingTask != null
        emptyAction.visibility = if (hasProvider && !canStart) View.GONE else View.VISIBLE
        emptyAction.text = if (canStart) pendingTask!!.actionLabel else "立即配置"
        emptyAction.setOnClickListener {
            val act = host ?: return@setOnClickListener
            if (canStart) {
                sendInput()
                return@setOnClickListener
            }
            val selected = cn.olfact.ai.AiFacade.get(act).providers.selected()
            val refresh = {
                updateProviderChip()
                updateEmptyState()
            }
            // 无供应商 → 添加框；有供应商但缺 Key（新装预置项）→ 直接补 Key 的密码框。
            if (selected == null) {
                AiActions.promptAddProvider(act, onSaved = refresh)
            } else {
                AiActions.promptApiKey(act, selected, onReady = refresh)
            }
        }
    }

    private fun chooseProvider() {
        val activity = activity as? ComponentActivity ?: return
        // 流式输出中切换供应商会出现「chip 显示新供应商、回答其实来自旧的」，
        // 且下一轮追问会把旧供应商的历史发给新供应商（审计 2026-12-22 P3）。
        if (isStreaming()) {
            Nav.toast("正在回答，先停止或等这一轮结束再切换供应商")
            return
        }
        val facade = cn.olfact.ai.AiFacade.get(activity)
        val providers = facade.providers.list().filter { it.enabled }
        if (providers.isEmpty()) {
            AiActions.promptAddProvider(activity, onSaved = {
                updateProviderChip()
                updateEmptyState()
            })
            return
        }
        val currentId = facade.providers.selected()?.id
        val labels = providers.map { "${it.name} · ${it.model}" }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("选择 AI 供应商")
            .setSingleChoiceItems(labels, providers.indexOfFirst { it.id == currentId }) { dialog, which ->
                facade.providers.select(providers[which].id)
                dialog.dismiss()
                updateProviderChip()
                updateEmptyState()
                Nav.toast("已切换到 ${providers[which].name}")
            }
            .setNegativeButton("管理供应商") { _, _ -> Nav.push(AiFragment()) }
            .setPositiveButton("取消", null)
            .show()
    }

    // ------------------------------------------------------------------ 发送 / 请求

    private fun sendInput() {
        if (isStreaming()) {
            stopRequest()
            return
        }
        val prompt = input.text?.toString()?.trim().orEmpty()
        if (prompt.isEmpty()) {
            Nav.toast("先输入问题再发送")
            return
        }
        // 首次入口发送必须保留 SUMMARY/TRANSLATE 任务；只有消费后才回到普通 CHAT。
        sendPrompt(prompt, modeForInput(pendingTask), fromInput = true)
    }

    private fun runQuickAction(task: AiMode) {
        if (isStreaming()) {
            Nav.toast("正在回答，先停止或等这一轮结束")
            return
        }
        val gate = when (task) {
            AiMode.SUMMARY -> K.AI_SUMMARY to "网页总结"
            AiMode.TRANSLATE_PAGE -> K.AI_TRANSLATE to "整页翻译"
            AiMode.TRANSLATE_SELECTION -> K.AI_SELECTION to "划词翻译"
            AiMode.CHAT -> null
        }
        if (gate != null && !AppSettings.get(gate.first)) {
            Nav.toast("已在设置里关闭「${gate.second}」")
            return
        }
        val prompt = when (task) {
            AiMode.SUMMARY -> "总结当前网页"
            AiMode.TRANSLATE_PAGE -> "翻译当前网页正文"
            AiMode.TRANSLATE_SELECTION -> "翻译选中的文字"
            AiMode.CHAT -> return
        }
        // 会话最初不是划词入口时，整页正文快照不能当选区：没有可用选区就先 toast，不添加气泡、不请求模型。
        if (task == AiMode.TRANSLATE_SELECTION && !hasSelectionContext()) {
            Nav.toast(AiActions.NO_SELECTION_MESSAGE)
            return
        }
        sendPrompt(prompt, task)
    }

    private fun sendPrompt(
        prompt: String,
        task: AiMode,
        contextOverride: String? = null,
        fromInput: Boolean = false,
    ): Boolean {
        if (isStreaming()) {
            Nav.toast("正在回答，先停止或等这一轮结束")
            return false
        }
        val activity = activity as? ComponentActivity ?: return false
        if (!isAdded || view == null) return false
        // prepare() 只会在用户显式点击开始/发送、快捷动作或重试时调用；补全配置后继续
        // 这次已经发起的请求，不会因为进入页面或保存配置本身而自动开始总结。
        val ready = AiActions.prepare(activity, onReady = {
            updateProviderChip()
            updateEmptyState()
            sendPrompt(prompt, task, contextOverride, fromInput)
        }) ?: return false
        if (fromInput && input.text?.toString()?.trim() == prompt.trim()) input.setText("")
        pendingTask?.let { pending ->
            pendingTask = null
            input.hint = "追问当前网页…"
            // 直接点另一项快捷动作也算确认该动作；没有被编辑的入口预填不再残留。
            if (!fromInput && input.text?.toString() == pending.prompt) input.setText("")
        }
        followScroll = true
        addUserBubble(prompt)
        val turn = AssistantTurn(prompt)
        savedTurns += turn
        val card = addAssistantCard()
        val attempt = Attempt(task, turn).apply { this.context = contextOverride }
        startAttempt(attempt, card, ready)
        return true
    }

    /**
     * 重试某一张失败卡片对应的那次请求：复用该次请求参数和已抽好的正文，不再重复用户气泡。
     *
     * 必须用闭包带进来的 [attempt] / [card]，不能读「最后一次请求」的全局状态：
     * 先失败 Q1、再问 Q2 之后点 Q1 的「重试」，旧实现会重跑 Q2（重复计费，Q1 仍是失败态）。
     */
    private fun retryAttempt(attempt: Attempt, card: AssistantCard) {
        if (isStreaming() || attempt.turn !in savedTurns || attempt.turn.answer != null) return
        if (attempt.task == AiMode.TRANSLATE_SELECTION && !AppSettings.get(K.AI_SELECTION)) {
            Nav.toast("已在设置里关闭「划词翻译」")
            return
        }
        val activity = activity as? ComponentActivity ?: return
        if (!isAdded || view == null) return
        // 保存完 Key/供应商后自动继续重试同一张卡片；此时 Key 已可用，不会再次弹同一缺口。
        val ready = AiActions.prepare(activity, onReady = { retryAttempt(attempt, card) }) ?: return
        card.text.setLength(0)
        card.body.text = ""
        card.actions.removeAllViews()
        card.actions.visibility = View.GONE
        followScroll = true
        startAttempt(attempt, card, ready)
    }

    private fun startAttempt(attempt: Attempt, card: AssistantCard, ready: AiActions.Ready) {
        lastAttempt = attempt
        streamingCard = card
        val token = ++requestToken
        card.state.visibility = View.VISIBLE
        card.state.text = "正在读取页面内容…"
        card.actions.visibility = View.GONE
        updateSendButton()
        job = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val context = attempt.context ?: loadContext(attempt.task)
                attempt.context = context
                if (requiresPage(attempt.task) && context.isNullOrBlank()) {
                    throw IllegalStateException(missingPageMessage(attempt.task))
                }
                // 长文总结：超过 6000 字不再只把前半段发给模型，先分块摘要再合并成稿；
                // 成稿就是首轮答案（不再二次请求模型）。短文本/翻译/追问走下面的原逻辑。
                if (longSummary.needsChunkedSummary(attempt.task, context)) {
                    runLongSummary(attempt, card, ready, context.orEmpty(), token)
                    return@launch
                }
                card.state.text = "正在回答…"
                val target = if (isTranslate(attempt.task)) {
                    ready.facade.translator.detectTarget(context.orEmpty())
                } else {
                    null
                }
                val messages = AssistantConversation.build(
                    system = systemPrompts(ready.provider, attempt.task, target),
                    pageContext = context,
                    history = savedTurns.historyBefore(attempt.turn),
                    input = attempt.prompt,
                )
                val params = ChatParams(
                    temperature = if (attempt.task == AiMode.CHAT) 0.5 else 0.2,
                    maxTokens = ready.provider.maxTokens,
                )
                val builder = StringBuilder()
                var truncated = false
                ready.facade.chat.stream(ready.provider, ready.apiKey, messages, params).collect { delta ->
                    if (delta.text.isNotEmpty()) {
                        builder.append(delta.text)
                        appendStream(card, delta.text)
                    }
                    if (delta.truncated) truncated = true
                }
                val answer = builder.toString().trim()
                if (answer.isEmpty()) throw IllegalStateException("服务端没有返回内容")
                if (token != requestToken) return@launch
                attempt.turn.answer = answer
                persistSession()
                finishCard(
                    card,
                    answer + if (truncated) TRUNCATED_NOTICE else "",
                    copyable = true,
                    retryable = false,
                )
            } catch (cancelled: CancellationException) {
                if (token != requestToken) return@launch
                // 主动停止：保留已收到的部分回答，后续追问仍能接着上下文。
                val partial = card.text.toString().trim()
                if (partial.isNotEmpty()) {
                    attempt.turn.answer = partial
                    persistSession()
                }
                card.body.text = partial
                card.state.visibility = View.VISIBLE
                card.state.text = if (partial.isEmpty()) "已停止" else "已停止 · 已保留部分回答"
                card.actions.removeAllViews()
                if (partial.isNotEmpty()) {
                    card.actions.addView(actionButton("复制") { copy(partial) })
                    card.actions.visibility = View.VISIBLE
                }
            } catch (failure: Throwable) {
                if (token != requestToken) return@launch
                card.state.visibility = View.VISIBLE
                card.state.text = "失败：${failure.message ?: "网络错误"}"
                card.actions.removeAllViews()
                // 只重试这张卡片的那次请求（闭包绑定），不依赖全局的「最后一次请求」。
                card.actions.addView(actionButton("重试") { retryAttempt(attempt, card) })
                if (card.body.text.isNullOrBlank()) {
                    card.body.text = ""
                } else {
                    card.actions.addView(actionButton("复制") { copy(card.body.text.toString()) })
                }
                card.actions.visibility = View.VISIBLE
            } finally {
                if (token == requestToken && isAdded) {
                    streamingCard = null
                    job = null
                    updateSendButton()
                    updateEmptyState()
                    followBottom()
                }
            }
        }
    }

    /**
     * 长文分块摘要的首轮请求（[LongSummaryController] 驱动）：
     * `Progress` 写状态行（「分段摘要 2/5」），`Delta` 流式追加卡片正文，
     * `Done.markdown` 直接作为 assistant 答案写进会话历史（不再发回模型二次总结）。
     * `Failed` 显示原因 +「重试」，不崩溃；取消由外层 catch 处理（保留已流出的部分正文）。
     */
    private suspend fun runLongSummary(
        attempt: Attempt,
        card: AssistantCard,
        ready: AiActions.Ready,
        context: String,
        token: Int,
    ) {
        card.state.visibility = View.VISIBLE
        card.state.text = LongSummaryController.START_STATUS
        val article = pageArticle(context)
        val outcome = longSummary.run(
            provider = ready.provider,
            apiKey = ready.apiKey,
            article = article,
            host = object : LongSummaryHost {
                override fun onProgress(status: String) {
                    if (token != requestToken) return
                    card.state.visibility = View.VISIBLE
                    card.state.text = status
                    followBottom()
                }

                override fun onDelta(delta: String) {
                    if (token != requestToken) return
                    appendStream(card, delta)
                }
            },
        )
        // 清空会话/切走后旧协程才收尾：不改卡片、不写历史。
        if (token != requestToken) return
        when (outcome) {
            is LongSummaryOutcome.Completed -> {
                attempt.turn.answer = outcome.answer
                // 分块摘要成稿作为当前会话的页面上下文：后续 CHAT 追问优先用它，
                // 并附原页面标题/地址（页面切换后由 activePageSummary 的地址校验自动失效）。
                pageSummary = AssistantPageSummary(
                    summary = outcome.answer,
                    title = article.title.takeIf { it.isNotBlank() },
                    url = article.url?.takeIf { it.isNotBlank() },
                )
                persistSession()
                finishCard(card, outcome.answer, copyable = true, retryable = false)
                // 成稿卡片给一行状态说明：用户能直接看到「后续追问基于这份摘要」。
                card.state.visibility = View.VISIBLE
                card.state.text = LongSummaryController.SUMMARY_CONTEXT_READY_STATUS
                updateContextHint()
                followBottom()
            }

            is LongSummaryOutcome.Failed -> {
                card.state.visibility = View.VISIBLE
                card.state.text = outcome.status
                card.actions.removeAllViews()
                if (LongSummaryController.retryable(outcome)) {
                    card.actions.addView(actionButton("重试") { retryAttempt(attempt, card) })
                }
                // 分块阶段或成稿流式阶段失败：已经流出的内容保留，允许复制。
                val partial = card.text.toString().trim()
                if (partial.isNotEmpty()) {
                    card.actions.addView(actionButton("复制") { copy(partial) })
                }
                card.actions.visibility = View.VISIBLE
                followBottom()
            }
        }
    }

    /** 分块摘要的 Article 元信息：会话页已替换浏览器页，标题/地址用标签页快照兜底（只影响结果展示）。 */
    private fun pageArticle(context: String): Article {
        val tab = BrowserSession.current()
        return Article(
            title = tab?.title?.takeIf { it.isNotBlank() } ?: "当前网页",
            text = context,
            url = tab?.url?.takeIf { it.isNotBlank() },
        )
    }

    /** 读取本轮要注入的正文：总结用 Readability 抽正文，翻译/问答用 innerText，划词用选区。 */
    private suspend fun loadContext(task: AiMode): String? {
        // 优先用入口处抓好的正文快照：进入会话页后浏览器页的 View 已销毁，
        // ActiveSurface 会被清空，只有快照能保证多轮追问仍带上下文。
        val snapshot = presetContext?.trim().orEmpty()
        if (task == AiMode.TRANSLATE_SELECTION) {
            // 只有以划词模式打开的会话，入口快照才是选区；SUMMARY / CHAT 带入的是整页正文，
            // 不能拿来当用户选中的文字。非划词入口只认显式 seedText，没有就按无选区处理。
            selectionContextFor(mode, presetContext, seedText)?.let { return it }
            if (mode != AiMode.TRANSLATE_SELECTION) return null
            val surface = AiActions.activeSurface() ?: return null
            return awaitJs(surface, AiActions.JS_SELECTION).trim().takeIf { it.isNotEmpty() }
        }
        // CHAT 追问：长文分块摘要完成后，优先把成稿（含原页面标题/地址）作为页面上下文，
        // 而不是继续只注入原始正文的前 6000 字。摘要不属于当前页（换了标签/地址）时退回原逻辑；
        // SUMMARY/TRANSLATE 仍使用原始正文，不受影响。
        if (task == AiMode.CHAT) {
            activePageSummary()?.let { summary ->
                AssistantSession.summaryContext(summary)?.let { return it }
            }
        }
        if (snapshot.isNotEmpty()) {
            return snapshot
        }
        val surface = AiActions.activeSurface() ?: return null
        val url = surface.url()
        return when (task) {
            AiMode.SUMMARY -> {
                val html = awaitJs(surface, AiActions.JS_PAGE_HTML)
                if (html.isBlank()) {
                    null
                } else {
                    withContext(Dispatchers.Default) {
                        runCatching { ReadabilityExtractor.extract(html, url).text }.getOrNull()
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    }
                }
            }

            AiMode.TRANSLATE_PAGE, AiMode.CHAT ->
                awaitJs(surface, AiActions.jsPageText()).trim().takeIf { it.isNotEmpty() }

            AiMode.TRANSLATE_SELECTION -> null
        }
    }

    /**
     * 当前会话是否还能拿到「选中的文字」：划词入口带入的选区 / 显式 seedText，
     * 或（仅划词入口）仍可读取实时选区的渲染器。整页正文快照不算选区。
     */
    private fun hasSelectionContext(): Boolean =
        selectionContextFor(mode, presetContext, seedText) != null ||
            (mode == AiMode.TRANSLATE_SELECTION && AiActions.activeSurface() != null)

    /**
     * 在页面里执行 JS 并挂起等待结果；渲染器不支持时返回空串而不是抛错。
     *
     * 回调可能永不返回（渲染进程卡死/页面已销毁），没有上限时整轮请求会一直停在
     * 「正在读取页面」；超时按空结果处理，后续 `requiresPage` 路径会自然提示缺少正文。
     */
    private suspend fun awaitJs(surface: BrowserSurface, script: String): String =
        withTimeoutOrNull(JS_TIMEOUT_MS) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { continuation ->
                    try {
                        surface.evaluateJavascript(script) { raw ->
                            if (continuation.isActive) continuation.resume(AiActions.unquote(raw))
                        }
                    } catch (_: Throwable) {
                        if (continuation.isActive) continuation.resume("")
                    }
                }
            }
        } ?: ""

    private fun systemPrompts(provider: AiProvider, task: AiMode, targetLanguage: String?): List<String> = buildList {
        provider.systemPrompt?.takeIf { it.isNotBlank() }?.let { add(it) }
        when (task) {
            AiMode.SUMMARY -> add(Prompts.directSummary("中文", 8))
            AiMode.TRANSLATE_PAGE, AiMode.TRANSLATE_SELECTION ->
                add(Prompts.translate(targetLanguage ?: "简体中文"))

            AiMode.CHAT -> add(CHAT_SYSTEM_PROMPT)
        }
    }

    private fun prepareInitialInput(savedInstanceState: Bundle?) {
        val restoredMode = savedInstanceState?.getString(KEY_PENDING_TASK)
            ?.let { name -> runCatching { AiMode.valueOf(name) }.getOrNull() }
        pendingTask = when {
            savedTurns.isNotEmpty() -> null
            savedInstanceState == null -> pendingTaskForEntry(mode, hasRestoredTurns = false)
            restoredMode != null -> pendingTaskForEntry(restoredMode, hasRestoredTurns = false)
            else -> null
        }
        val pending = pendingTask
        if (pending != null) {
            input.setText(savedInstanceState?.getString(KEY_INPUT_DRAFT) ?: pending.prompt)
            input.setSelection(input.text.length)
            input.hint = "可修改指令，点击${pending.actionLabel}后发送"
            return
        }
        val draft = savedInstanceState?.getString(KEY_INPUT_DRAFT)
        if (draft != null) {
            input.setText(draft)
            input.setSelection(input.text.length)
            return
        }
        when (mode) {
            AiMode.CHAT -> {
                val preset = seedText?.trim().orEmpty()
                if (preset.isNotEmpty()) {
                    input.setText(preset)
                    input.setSelection(input.text.length)
                    ImeInput.focusAndShow(input)
                }
            }

            else -> Unit
        }
    }

    private fun stopRequest() {
        job?.cancel()
        job = null
        updateSendButton()
    }

    // ------------------------------------------------------------------ 消息视图

    private fun addUserBubble(text: String) {
        val ctx = requireContext()
        emptyColumn.visibility = View.GONE
        val bubble = TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(colorOf(R.color.text_primary))
            setLineSpacing(0f, 1.35f)
            setPadding(ctx.dpF(14f), ctx.dpF(10f), ctx.dpF(14f), ctx.dpF(10f))
            background = roundedBg(colorOf(R.color.soft), 16f)
            setTextIsSelectable(true)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        row.addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        messagesColumn.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = ctx.dpF(8f)
            // 气泡最宽不超过约 82%，右侧留出「是我的提问」的视觉空间。
            val max = (resources.displayMetrics.widthPixels * 0.82f).toInt()
            bubble.maxWidth = max
        })
        followBottom()
    }

    private fun addAssistantCard(): AssistantCard {
        val ctx = requireContext()
        emptyColumn.visibility = View.GONE
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(colorOf(R.color.card), 16f)
            elevation = ctx.dpF(1f).toFloat()
            setPadding(ctx.dpF(14f), ctx.dpF(10f), ctx.dpF(14f), ctx.dpF(10f))
        }
        val role = TextView(ctx).apply {
            text = "AI"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(colorOf(R.color.text_hint))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, 0, 0, ctx.dpF(4f))
        }
        val body = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(colorOf(R.color.text_primary))
            setLineSpacing(0f, 1.35f)
            setTextIsSelectable(true)
        }
        val state = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(colorOf(R.color.text_secondary))
            visibility = View.GONE
        }
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        card.addView(role)
        card.addView(body)
        card.addView(state)
        card.addView(actions)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        row.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        messagesColumn.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = ctx.dpF(8f)
        })
        followBottom()
        return AssistantCard(row, body, state, actions)
    }

    private fun actionButton(label: String, onClick: () -> Unit): TextView {
        val ctx = requireContext()
        return TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ctx.accentTextColor())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(ctx.dpF(10f), ctx.dpF(6f), ctx.dpF(10f), ctx.dpF(6f))
            setOnClickListener { onClick() }
        }
    }

    /** 流式增量可能几十毫秒就来一段；每段都 setText 会整块重新排版，80ms 合并一次（同 AiSheet）。 */
    private fun appendStream(card: AssistantCard, delta: String) {
        card.text.append(delta)
        if (card.flushPending) return
        card.flushPending = true
        handler.postDelayed({
            card.flushPending = false
            if (card !== streamingCard) return@postDelayed
            card.body.text = card.text.toString()
            followBottom()
        }, 80L)
    }

    private fun finishCard(
        card: AssistantCard,
        finalText: String,
        copyable: Boolean,
        retryable: Boolean,
        attempt: Attempt? = null,
    ) {
        card.text.setLength(0)
        card.text.append(finalText)
        card.body.text = finalText
        card.state.visibility = View.GONE
        card.actions.removeAllViews()
        if (copyable) card.actions.addView(actionButton("复制") { copy(finalText) })
        // 可重试时必须绑定这张卡片对应的那次请求：没有 attempt 就不给「重试」，
        // 避免又退化成重跑「最后一次请求」。
        val retryBound = retryable && attempt != null
        if (retryBound) attempt?.let { card.actions.addView(actionButton("重试") { retryAttempt(it, card) }) }
        card.actions.visibility = if (copyable || retryBound) View.VISIBLE else View.GONE
        followBottom()
    }

    // ------------------------------------------------------------------ 会话操作

    /**
     * 当前页可用的长文摘要：地址与当前标签页一致才算，避免换了页面后仍用旧摘要当追问依据。
     * 两侧地址都为空（标签页快照不可用的会话）时视为同一页，与原正文快照的兜底一致。
     */
    private fun activePageSummary(): AssistantPageSummary? {
        val summary = pageSummary ?: return null
        return summary.takeIf { AssistantSession.matchesPage(it, BrowserSession.current()?.url) }
    }

    /**
     * 把最近若干轮对话 + 摘要上下文写入本地（裁剪、上限与编码在纯 JVM 的 [AssistantSession] 里）。
     * 流式中的半截回答已经在调用点写进 turn.answer 后再调用，所以重建能接着看到已保留的内容。
     */
    private fun persistSession() {
        val ctx = context?.applicationContext ?: return
        AiSessionStore.save(
            ctx,
            AssistantSessionSnapshot(
                turns = savedTurns.map { AssistantSessionTurn(it.prompt, it.answer) },
                summary = pageSummary,
            ),
        )
    }

    /**
     * 没有 saved state 的新 Fragment（返回后重新进入、进程重建）从本地快照恢复最近 N 轮对话
     * 与长文摘要页上下文。恢复出来的回答是只读成稿卡片，可复制，不提供重试。
     */
    private fun restorePersistedSession() {
        val snapshot = AiSessionStore.load(requireContext())
        pageSummary = snapshot.summary
        snapshot.turns.forEach { turn ->
            val answer = turn.answer.orEmpty()
            addUserBubble(turn.prompt)
            val card = addAssistantCard()
            card.text.append(answer)
            card.body.text = answer
            finishCard(card, answer, copyable = true, retryable = false)
            savedTurns += AssistantTurn(turn.prompt, answer)
        }
    }

    private fun clearConversation() {
        val activity = activity as? ComponentActivity ?: return
        if (savedTurns.isEmpty() && !isStreaming() && pageSummary == null) {
            Nav.toast("当前会话还是空的")
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("清空会话")
            .setMessage("将清空当前 AI 会话的消息、长文摘要上下文与本地会话记录，供应商配置不受影响。")
            .setPositiveButton("清空") { _, _ ->
                requestToken++
                job?.cancel()
                job = null
                streamingCard = null
                lastAttempt = null
                savedTurns.clear()
                pageSummary = null
                context?.applicationContext?.let { AiSessionStore.clear(it) }
                handler.removeCallbacksAndMessages(null)
                while (messagesColumn.childCount > 1) {
                    messagesColumn.removeViewAt(messagesColumn.childCount - 1)
                }
                updateSendButton()
                updateEmptyState()
                updateContextHint()
                Nav.toast("已清空会话")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun copy(text: String) {
        if (text.isBlank()) return
        val manager = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (manager == null) {
            Nav.toast("当前系统不支持复制")
            return
        }
        manager.setPrimaryClip(ClipData.newPlainText("ai", text))
        Nav.toast("已复制")
    }

    private fun restoreTurns(bundle: Bundle?) {
        val saved = bundle?.getStringArrayList(KEY_TURNS).orEmpty()
        var pendingUser: AssistantTurn? = null
        saved.forEach { entry ->
            val role = entry.substringBefore(TURN_SEPARATOR)
            val text = entry.substringAfter(TURN_SEPARATOR)
            when (role) {
                TURN_USER -> {
                    addUserBubble(text)
                    pendingUser = AssistantTurn(text).also { savedTurns += it }
                }

                TURN_INTERRUPTED -> {
                    restoreInterruptedTurn(bundle, pendingUser)
                    pendingUser = null
                }

                TURN_ASSISTANT -> {
                    val turn = pendingUser ?: return@forEach
                    val card = addAssistantCard()
                    card.text.append(text)
                    card.body.text = text
                    finishCard(card, text, copyable = true, retryable = false)
                    turn.answer = text
                    pendingUser = null
                }
            }
        }
        // 兼容没有中断标记的旧版本：当时只有最后一轮能够重试。
        if (saved.none { it.startsWith(TURN_INTERRUPTED + TURN_SEPARATOR) }) {
            restoreInterruptedTurn(bundle, pendingUser)
        }
    }

    /**
     * 重建前还在流式输出：补一张「上次回答被中断」的卡片并给「重试」（AUD-04）。
     *
     * 只恢复 `task` + 问题 + 已收到的片段；页面正文/选区不进 Bundle（长文可能几十 KB，
     * 会顶到 TransactionTooLarge），重试时由 [startAttempt] 的 `loadContext` 重新读取。
     */
    private fun restoreInterruptedTurn(bundle: Bundle?, pendingUser: AssistantTurn?) {
        val state = bundle ?: return
        val prompt = state.getString(KEY_INTERRUPTED_PROMPT)?.takeIf { it.isNotBlank() } ?: return
        if (pendingUser == null || pendingUser.prompt != prompt) return
        val partial = state.getString(KEY_INTERRUPTED_TEXT).orEmpty()
        val task = state.getString(KEY_INTERRUPTED_TASK)
            ?.let { name -> runCatching { AiMode.valueOf(name) }.getOrNull() }
            ?: AiMode.CHAT
        val card = addAssistantCard()
        card.text.append(partial)
        card.body.text = partial
        card.state.visibility = View.VISIBLE
        card.state.text = if (partial.isBlank()) {
            "上次回答被中断 · 可重试"
        } else {
            "上次回答被中断 · 已保留部分内容"
        }
        // 这一轮的请求参数跟着卡片一起进闭包：重建后点「重试」必须重跑这条被中断的请求。
        val attempt = Attempt(task, pendingUser)
        card.actions.removeAllViews()
        card.actions.addView(actionButton("重试") { retryAttempt(attempt, card) })
        card.actions.visibility = View.VISIBLE
        lastAttempt = attempt
        followBottom()
    }

    // ------------------------------------------------------------------ 状态

    private fun isStreaming(): Boolean = streamingCard != null

    private fun updateSendButton() {
        if (!::send.isInitialized) return
        val streaming = isStreaming()
        send.setImageResource(if (streaming) R.drawable.ai_ic_stop else R.drawable.ai_ic_send)
        send.imageTintList = ColorStateList.valueOf(
            when {
                streaming -> colorOf(R.color.danger)
                input.text.isNullOrBlank() -> colorOf(R.color.text_hint)
                else -> requireContext().accentTextColor()
            }
        )
        send.contentDescription = when {
            streaming -> "停止"
            pendingTask != null -> pendingTask!!.actionLabel
            else -> "发送"
        }
    }

    private fun followBottom() {
        if (!::scroll.isInitialized) return
        scroll.post {
            if (followScroll) scroll.fullScroll(ScrollView.FOCUS_DOWN)
        }
    }

    private fun isNearBottom(): Boolean {
        if (!::scroll.isInitialized) return true
        val content = scroll.getChildAt(0) ?: return true
        val distance = content.bottom - scroll.height - scroll.scrollY
        val edge = context?.dpF(24f) ?: 24
        return distance <= edge
    }

    private fun requiresPage(task: AiMode): Boolean = requiresPageForTask(task)

    private fun isTranslate(task: AiMode): Boolean =
        task == AiMode.TRANSLATE_PAGE || task == AiMode.TRANSLATE_SELECTION

    private fun missingPageMessage(task: AiMode): String = when (task) {
        // 进程重建后正文快照已丢、浏览器页也没了：重试必然失败，要告诉用户下一步怎么做。
        AiMode.SUMMARY, AiMode.TRANSLATE_PAGE ->
            "页面内容已丢失（应用可能被系统回收），请回到浏览器重新发起总结/翻译"
        AiMode.TRANSLATE_SELECTION ->
            "选区已丢失，请回到浏览器重新选中文字后再点「翻译选中」"
        AiMode.CHAT -> ""
    }

    companion object {
        private const val ARG_MODE = "mode"
        private const val ARG_SEED = "seed"
        private const val ARG_PAGE_CONTEXT = "pageContext"

        /** true = 正文在 [AiPageContextHolder] 里（不进 Bundle，避免长文撑爆 saved state）。 */
        private const val ARG_CONTEXT_IN_MEMORY = "pageContextInMemory"
        private const val KEY_TURNS = "turns"
        /** 重建时还没收尾的请求（AUD-04）：问题 / 任务类型 / 已收到的片段。 */
        private const val KEY_INTERRUPTED_PROMPT = "interruptedPrompt"
        private const val KEY_INTERRUPTED_TASK = "interruptedTask"
        private const val KEY_INTERRUPTED_TEXT = "interruptedText"
        private const val KEY_PENDING_TASK = "pendingTask"
        private const val KEY_INPUT_DRAFT = "inputDraft"

        /** saved state 的字符预算：长对话只恢复最近的部分，避免 Binder 事务超限。 */
        private const val MAX_SAVED_TURNS_CHARS = 32_000
        private const val MAX_SAVED_PARTIAL_CHARS = 4_000
        /** `evaluateJavascript` 回调超时：渲染器卡死时不把整轮请求一直挂起。 */
        private const val JS_TIMEOUT_MS = 4_000L
        private const val TURN_SEPARATOR = "\u0000"
        private const val TURN_USER = "U"
        private const val TURN_ASSISTANT = "A"
        private const val TURN_INTERRUPTED = "I"

        private const val CHAT_SYSTEM_PROMPT =
            "你是 olfact 浏览器的 AI 助手。基于提供的当前网页内容回答用户问题；" +
                "网页里没有的信息不要编造，直接说明不知道。用中文简洁作答，需要分点时每条以「- 」开头。"

        private const val TRUNCATED_NOTICE =
            "\n\n提示：达到输出上限，回答可能被截断；可在设置 → AI 供应商调高「最大输出 Tokens」。"

        fun newInstance(
            mode: AiMode,
            seedText: String? = null,
            pageContext: String? = null,
            contextInMemory: Boolean = false,
        ): AiAssistantFragment =
            AiAssistantFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, mode.name)
                    putString(ARG_SEED, seedText)
                    putString(ARG_PAGE_CONTEXT, pageContext)
                    putBoolean(ARG_CONTEXT_IN_MEMORY, contextInMemory)
                }
            }
    }
}

/**
 * 需要页面上下文的轮次：总结 / 整页翻译 / 划词翻译。
 * 划词翻译没有选区时同样不能请求模型（由 startAttempt 统一拦截并给出缺失提示）。
 */
internal fun requiresPageForTask(task: AiMode): Boolean =
    task == AiMode.SUMMARY || task == AiMode.TRANSLATE_PAGE || task == AiMode.TRANSLATE_SELECTION

/**
 * 划词任务可用的选区文本。
 *
 * 只有以 [AiMode.TRANSLATE_SELECTION] 打开的会话，入口抓到的 `presetContext` 才是用户选区；
 * SUMMARY / TRANSLATE_PAGE / CHAT 入口带入的 `presetContext` 是整页正文，不能当作选中文字。
 * 非划词入口的会话只认调用方显式传入的 `seedText`，没有就视为没有选区（返回 null）。
 */
internal fun selectionContextFor(
    entryMode: AiMode,
    presetContext: String?,
    seedText: String?,
): String? {
    val preset = presetContext?.trim().orEmpty()
    val seed = seedText?.trim().orEmpty()
    return when (entryMode) {
        AiMode.TRANSLATE_SELECTION -> preset.ifEmpty { seed }.takeIf { it.isNotEmpty() }
        else -> seed.takeIf { it.isNotEmpty() }
    }
}
