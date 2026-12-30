package cn.olfact.app.ui.download

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.core.uikit.dpF
import cn.olfact.download.DownloadKind
import cn.olfact.download.DownloadKeys
import cn.olfact.download.DownloadSpec
import cn.olfact.download.DownloaderKind
import cn.olfact.download.external.ExternalDownloaders
import cn.olfact.download.util.Http
import java.util.Locale

/**
 * 添加文件下载（对照原版截图 01）。
 *
 * 字段顺序与原版一致：文件名称 / 文件所在网址（支持 m3u8）/ 文件后缀（留空自动识别）
 * / 内置下载器·其它下载器 / 文件大小 / 安全提示 / 取消·下载。
 *
 * 真实逻辑保留：
 * - 后缀推断（文件名 → URL 路径 → 留空交给下载器按 MIME 识别）；
 * - 内置下载器走队列（分块大小、线程数等设置由 download 模块统一处理）；
 * - 其它下载器把链接交给系统里已安装的外部下载器（ADM/1DM/迅雷…），没有则提示。
 */
object AddDownloadSheet {

    /** 当前显示的对话框：重复点「新增下载」先收起旧的。 */
    private var current: AlertDialog? = null

    /** Activity 销毁时清掉静态引用。 */
    fun dismiss() {
        current?.takeIf { it.isShowing }?.dismiss()
        current = null
    }

    fun show(
        context: Context,
        initialUrl: String? = null,
        suggestedName: String? = null,
        sizeBytes: Long = -1L,
        onConfirm: (url: String, name: String?) -> Unit
    ) {
        current?.takeIf { it.isShowing }?.dismiss()
        // 下载器档位读的是设置里的「自定义下载器」（原版 17 第一行），
        // 不再是对话框私有的 prefs：设置页里选了外部下载器，这里也必须一致。
        var useExternal = currentDownloader() == DownloaderKind.EXTERNAL

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.media_bg_dialog)
            setPadding(dp(context, 22f), dp(context, 20f), dp(context, 22f), dp(context, 10f))
        }

        root.addView(TextView(context).apply {
            text = "添加文件下载"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, context.resources.getDimension(R.dimen.media_dialog_title))
            setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, dp(context, 6f))
        })

        // ---- 文件名称 ----
        val initialName = suggestedName?.takeIf { it.isNotBlank() }
            ?: deriveNameFromUrl(initialUrl)
        root.addView(fieldLabel(context, "文件名称"))
        val nameEdit = field(context, "文件名称").apply {
            setText(initialName.orEmpty())
            setSelection(text.length)
        }
        root.addView(nameEdit)

        // ---- 文件所在网址 ----
        root.addView(fieldLabel(context, "文件所在网址，支持m3u8"))
        val urlEdit = field(
            context,
            "https://example.com/file.mp4",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        ).apply {
            setText(initialUrl.orEmpty())
            setSelection(text.length)
        }
        root.addView(urlEdit)

        // ---- 文件后缀 + 从文件名提取 ----
        root.addView(sectionSpacer(context, 12f))
        val suffixEdit = field(
            context,
            "文件后缀，留空自动识别，建议留空",
            InputType.TYPE_CLASS_TEXT
        ).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        val suffixRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        suffixRow.addView(suffixEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        suffixRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.mj_ic_file)
            imageTintList = ContextCompat.getColorStateList(context, R.color.media_text_secondary)
            // 图形保持 18dp 视觉尺寸，热区放大到 40dp（AUD-06）。
            setPadding(dp(context, 11f), dp(context, 11f), dp(context, 11f), dp(context, 11f))
            contentDescription = "从文件名提取后缀"
            setOnClickListener {
                val guessed = inferSuffix(nameEdit.text.toString(), urlEdit.text.toString())
                if (guessed.isNullOrBlank()) {
                    toast(context, "没能从文件名/网址识别后缀，请手动填写")
                } else {
                    suffixEdit.setText(guessed)
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, 40f), dp(context, 40f))
        })
        root.addView(suffixRow)

        // ---- 下载器选择（内置 / 其它）+ 说明 ----
        root.addView(sectionSpacer(context, 14f))
        val builtInPill = pill(context, "内置下载器")
        val externalPill = pill(context, "其它下载器")
        val infoIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_info)
            imageTintList = ContextCompat.getColorStateList(context, R.color.media_accent)
            // 图形保持 22dp 视觉尺寸，热区放大到 40dp（AUD-06）。
            setPadding(dp(context, 9f), dp(context, 9f), dp(context, 9f), dp(context, 9f))
            contentDescription = "下载器说明"
            layoutParams = LinearLayout.LayoutParams(dp(context, 40f), dp(context, 40f))
            setOnClickListener {
                AlertDialog.Builder(context)
                    .setTitle("下载器说明")
                    .setMessage(
                        "内置下载器：断点续传、分块并发、M3U8 合并，线程数与分块大小在「设置 - 下载相关」里调。\n\n" +
                            "其它下载器：把链接交给系统里已安装的 ADM / 1DM / 迅雷 等外部下载器。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
        val downloaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        downloaderRow.addView(builtInPill)
        downloaderRow.addView(externalPill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(context, 10f) })
        downloaderRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        downloaderRow.addView(infoIcon)
        root.addView(downloaderRow)

        // 「其它下载器」选中时才显示：装了几个外部下载器、当前用哪一个（对齐原版可切换的行为）。
        lateinit var externalPick: TextView
        fun refreshExternalHint() {
            if (!useExternal) {
                externalPick.visibility = View.GONE
                return
            }
            val installed = ExternalDownloaders.available(context)
            val preferred = externalPackage()
            val chosen = installed.firstOrNull { it.packageName == preferred }
            externalPick.text = when {
                installed.isEmpty() -> "未检测到已安装的外部下载器；点「下载」会回退内置下载器"
                chosen != null -> "外部下载器：${chosen.label}（点击切换）"
                else -> "外部下载器：自动选择（共 ${installed.size} 个可用，点击切换）"
            }
            externalPick.visibility = View.VISIBLE
        }
        externalPick = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.media_accent))
            setPadding(0, dp(context, 6f), 0, 0)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val installed = ExternalDownloaders.available(context)
                if (installed.isEmpty()) {
                    toast(context, "没有检测到已安装的外部下载器")
                    return@setOnClickListener
                }
                val labels = listOf("自动选择") + installed.map { it.label }
                val preferred = externalPackage()
                val currentIndex = installed.indexOfFirst { it.packageName == preferred }.let { if (it >= 0) it + 1 else 0 }
                Dialogs.choose(context, "选择外部下载器", labels, currentIndex) { picked ->
                    setExternalPackage(if (picked == 0) "" else installed[picked - 1].packageName)
                    refreshExternalHint()
                }
            }
        }
        root.addView(externalPick)

        fun refreshPills() {
            val accent = ContextCompat.getColor(context, R.color.media_accent)
            val normal = ContextCompat.getColor(context, R.color.media_text_primary)
            builtInPill.apply {
                background = ContextCompat.getDrawable(
                    context,
                    if (useExternal) R.drawable.media_bg_pill_outline else R.drawable.media_bg_pill_selected
                )
                setTextColor(if (useExternal) normal else accent)
            }
            externalPill.apply {
                background = ContextCompat.getDrawable(
                    context,
                    if (useExternal) R.drawable.media_bg_pill_selected else R.drawable.media_bg_pill_outline
                )
                setTextColor(if (useExternal) accent else normal)
            }
        }
        builtInPill.setOnClickListener {
            useExternal = false
            setDownloader(DownloaderKind.BUILTIN)
            refreshPills()
            refreshExternalHint()
        }
        externalPill.setOnClickListener {
            useExternal = true
            setDownloader(DownloaderKind.EXTERNAL)
            refreshPills()
            refreshExternalHint()
        }
        refreshPills()
        refreshExternalHint()

        // ---- 大小 + 安全提示 ----
        val sizeView = TextView(context).apply {
            text = if (sizeBytes > 0) {
                String.format(
                    Locale.getDefault(),
                    "%s (%d个字节)",
                    DownloadFormat.size(sizeBytes),
                    sizeBytes
                )
            } else {
                ""
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
            setPadding(0, dp(context, 10f), 0, 0)
            visibility = if (sizeBytes > 0) View.VISIBLE else View.GONE
        }
        root.addView(sizeView)

        /** 最近一次探测的 URL：同一个 URL 不重复探测；URL 变了必须重新探。 */
        var probeUrl = ""
        /** 探测令牌：换 URL 后旧线程的结果不能再落地覆盖新结果。 */
        var probeToken = 0

        /**
         * HEAD 探测大小（原版 01 的「55.98MB (58699748个字节)」）。
         *
         * 必须在后台线程：弱网下 HEAD 可能几百毫秒，主线程会卡住对话框。
         * 探不到就不显示——大小只是参考信息，不能阻塞「下载」。
         */
        fun probeSize(rawUrl: String) {
            if (!rawUrl.startsWith("http://", true) && !rawUrl.startsWith("https://", true)) return
            if (rawUrl == probeUrl) return
            probeUrl = rawUrl
            val token = ++probeToken
            sizeView.text = "正在获取文件大小…"
            sizeView.visibility = View.VISIBLE
            val spec = DownloadSpec(
                url = rawUrl,
                kind = DownloadKind.detect(rawUrl),
                fileName = nameEdit.text.toString().ifBlank { "download" },
            )
            Thread {
                val size = runCatching { Http.probeSizeBlocking(spec) }.getOrDefault(-1L)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    // 期间用户改了网址：这次结果已经过期，丢弃。
                    if (token != probeToken) return@post
                    if (size > 0) {
                        sizeView.text = String.format(Locale.getDefault(), "%s (%d个字节)", DownloadFormat.size(size), size)
                        sizeView.visibility = View.VISIBLE
                    } else {
                        // 探不到时也保留一行「大小未知」并复位标记，让用户知道结果，
                        // 同时下次换回这个 URL 还能再探。
                        probeUrl = ""
                        sizeView.text = "大小未知（服务器未返回）"
                        sizeView.visibility = View.VISIBLE
                    }
                }
            }.apply {
                name = "olfact-head-probe"
                isDaemon = true
            }.start()
        }
        if (sizeBytes <= 0) initialUrl?.takeIf { it.isNotBlank() }?.let { probeSize(it) }

        val warnView = TextView(context).apply {
            text = "注意自行识别软件安全性"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
            setPadding(0, dp(context, 4f), 0, 0)
        }
        root.addView(warnView)

        val errorView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFE5484D.toInt())
            setPadding(0, dp(context, 6f), 0, 0)
            visibility = View.GONE
        }
        root.addView(errorView)

        fun updateWarn() {
            val suffix = suffixEdit.text.toString().trim().removePrefix(".").lowercase(Locale.getDefault())
            val nameApk = nameEdit.text.toString().trim().lowercase(Locale.getDefault()).endsWith(".apk")
            warnView.visibility = if (suffix == "apk" || nameApk) View.VISIBLE else View.GONE
        }
        // 触摸模式下点「下载」不会让输入框失焦，只挂焦点变化会让 APK 安全提示不出现（AUD-07）；
        // 两个输入框都挂文本变化，焦点变化仅作兜底（切到别的输入框时重算一次）。
        suffixEdit.doAfterTextChanged { updateWarn() }
        nameEdit.doAfterTextChanged { updateWarn() }
        // 改了内容就把上一次的红字收掉，避免「明明改对了还挂着旧错误」。
        urlEdit.doAfterTextChanged {
            errorView.visibility = View.GONE
            // 改了网址：旧的大小/「正在获取」立刻失效，避免张冠李戴。
            val raw = it?.toString()?.trim().orEmpty()
            if (raw != probeUrl) {
                probeToken++
                probeUrl = ""
                sizeView.visibility = View.GONE
            }
        }
        suffixEdit.doAfterTextChanged { errorView.visibility = View.GONE }
        nameEdit.doAfterTextChanged { errorView.visibility = View.GONE }
        suffixEdit.setOnFocusChangeListener { _, _ -> updateWarn() }
        nameEdit.setOnFocusChangeListener { _, _ -> updateWarn() }
        updateWarn()

        // ---- 取消 / 下载 ----
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 14f), 0, 0)
        }
        val cancel = dialogButton(context, "取消").apply {
            setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
        }
        val confirm = dialogButton(context, "下载")
        buttonRow.addView(cancel)
        buttonRow.addView(confirm, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(context, 14f) })
        root.addView(buttonRow)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(
                root,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        val dialog = AlertDialog.Builder(context).setView(scroll).create()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setCanceledOnTouchOutside(false)

        fun validSuffix(): String? = suffixEdit.text.toString().trim()
            .removePrefix(".").lowercase(Locale.getDefault())
            .takeIf { it.isNotBlank() && it.matches(Regex("[a-z0-9]{1,8}")) }

        confirm.setOnClickListener {
            val rawUrl = urlEdit.text.toString().trim()
            if (rawUrl.isBlank()) {
                showError(errorView, "请输入下载网址")
                urlEdit.requestFocus()
                return@setOnClickListener
            }
            if (!rawUrl.startsWith("http://", true) && !rawUrl.startsWith("https://", true)) {
                showError(errorView, "只支持 http/https 下载地址")
                urlEdit.requestFocus()
                return@setOnClickListener
            }
            val rawSuffix = suffixEdit.text.toString().trim().removePrefix(".")
            if (rawSuffix.isNotBlank() && validSuffix() == null) {
                showError(errorView, "后缀只能是不超过 8 位的字母或数字")
                suffixEdit.requestFocus()
                return@setOnClickListener
            }
            val fileName = buildFileName(
                name = nameEdit.text.toString(),
                suffix = validSuffix(),
                url = rawUrl
            )
            errorView.visibility = View.GONE
            if (useExternal) {
                val spec = DownloadSpec(
                    url = rawUrl,
                    kind = DownloadKind.detect(rawUrl),
                    fileName = fileName,
                )
                // 优先用户选定的外部下载器；没装就退到任意已装的，再不行回退内置并提示。
                val dispatched = ExternalDownloaders.dispatch(context, spec, externalPackage())
                if (dispatched == null) {
                    if (ExternalDownloaders.available(context).isEmpty()) {
                        toast(context, "没有可用的外部下载器，已改用内置下载器")
                        onConfirm(rawUrl, fileName)
                    } else {
                        // 有下载器但唤不起（权限/版本差异）：交给系统选择器再试一次。
                        if (!ExternalDownloaders.launchChooser(context, spec)) {
                            toast(context, "外部下载器唤起失败，已改用内置下载器")
                            onConfirm(rawUrl, fileName)
                        }
                    }
                } else {
                    // 空串 = 已弹系统选择器，没有具体包名可显示。
                    toast(
                        context,
                        if (dispatched.isBlank()) "已交给外部应用下载"
                        else "已交给 ${ExternalDownloaders.labelOf(dispatched)}"
                    )
                }
            } else {
                onConfirm(rawUrl, fileName)
            }
            dialog.dismiss()
        }
        cancel.setOnClickListener { dialog.dismiss() }

        current = dialog
        dialog.setOnDismissListener { if (current === dialog) current = null }
        dialog.show()
        // 网址是用户手动填写/粘贴进来的：失焦时再探一次大小。
        urlEdit.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) probeSize(urlEdit.text.toString().trim())
        }
        dialog.window?.apply {
            val width = (context.resources.displayMetrics.widthPixels -
                dp(context, 28f) * 2).coerceAtLeast(dp(context, 240f))
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // 手填场景先聚焦网址；从长按/网页带 URL 进来时用户多半在改文件名。
        ImeInput.open(dialog, if (initialUrl.isNullOrBlank()) urlEdit else nameEdit)
    }

    // ---------------- 表单小件 ----------------

    private fun fieldLabel(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_PX, context.resources.getDimension(R.dimen.media_field_label))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
        setPadding(0, dp(context, 10f), 0, dp(context, 2f))
    }

    private fun field(
        context: Context,
        hintText: String,
        type: Int = InputType.TYPE_CLASS_TEXT
    ): EditText = EditText(context).apply {
        hint = hintText
        inputType = type
        setTextSize(TypedValue.COMPLEX_UNIT_PX, context.resources.getDimension(R.dimen.media_field_text))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
        setHintTextColor(ContextCompat.getColor(context, R.color.media_text_hint))
        setBackgroundResource(R.drawable.media_bg_field_line)
        minHeight = dp(context, 44f)
        maxLines = 2
        setPadding(dp(context, 4f), dp(context, 8f), dp(context, 4f), dp(context, 8f))
    }

    private fun pill(context: Context, label: String): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_PX, context.resources.getDimension(R.dimen.media_pill_text))
        gravity = Gravity.CENTER
        minHeight = dp(context, 32f)
        setPadding(dp(context, 14f), dp(context, 5f), dp(context, 14f), dp(context, 5f))
        isClickable = true
        isFocusable = true
    }

    private fun dialogButton(context: Context, label: String): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(ContextCompat.getColor(context, R.color.media_accent))
        gravity = Gravity.CENTER
        setPadding(dp(context, 12f), dp(context, 10f), dp(context, 12f), dp(context, 10f))
        isClickable = true
        isFocusable = true
    }

    private fun sectionSpacer(context: Context, heightDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(context, heightDp))
    }

    private fun showError(view: TextView, message: String) {
        view.text = message
        view.visibility = View.VISIBLE
        // 错误文字在表单底部，键盘弹起时会被推出可视区：同一句再用 toast 说一次，
        // 用户点「下载」后无论如何都能看到反馈（UI 复核）。
        toast(view.context, message)
    }

    private fun toast(context: Context, message: String) {
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    // ---------------- 下载器设置（原版 17「自定义下载器」）----------------

    /** 读当前档位；设置未初始化时按内置处理（不能因为设置读失败就没有下载器）。 */
    private fun currentDownloader(): DownloaderKind = runCatching {
        DownloaderKind.fromId(AppSettings.get(DownloadKeys.DOWNLOADER))
    }.getOrDefault(DownloaderKind.BUILTIN)

    private fun setDownloader(kind: DownloaderKind) {
        runCatching { AppSettings.set(DownloadKeys.DOWNLOADER, kind.id) }
    }

    private fun externalPackage(): String = runCatching {
        AppSettings.get(DownloadKeys.EXTERNAL_PKG)
    }.getOrDefault("")

    private fun setExternalPackage(packageName: String) {
        runCatching { AppSettings.set(DownloadKeys.EXTERNAL_PKG, packageName) }
    }

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    // ---------------- 文件名 / 后缀推断 ----------------

    /** 从 URL 末段猜一个文件名（解码 %xx；没有像样末段就不猜）。 */
    fun deriveNameFromUrl(url: String?): String? {
        val raw = url?.takeIf { it.isNotBlank() } ?: return null
        val segment = runCatching { Uri.parse(raw).lastPathSegment }.getOrNull()
            ?.takeIf { it.isNotBlank() && !it.contains(':') }
            ?: return null
        val decoded = runCatching { Uri.decode(segment) }.getOrDefault(segment).trim()
        if (decoded.isBlank() || decoded == "/") return null
        return sanitizeFileName(decoded)
    }

    /** 从文件名或 URL 推断后缀（只取像扩展名的 1-8 位字母数字）。 */
    fun inferSuffix(name: String?, url: String?): String? {
        fun from(value: String?): String? {
            val base = value?.trim()?.takeIf { it.isNotBlank() } ?: return null
            val ext = base.substringAfterLast('.', "").lowercase(Locale.getDefault())
            return ext.takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
        }
        from(name)?.let { return it }
        return from(url?.substringBefore('?')?.substringBefore('#'))
    }

    /**
     * 组合最终文件名：显式后缀优先；名字里已经带同后缀时不重复追加；
     * 名字留空时用 URL 末段兜底，仍没有就生成一个带时间戳的名字。
     */
    fun buildFileName(name: String?, suffix: String?, url: String): String {
        val cleaned = sanitizeFileName(name.orEmpty())
        val base = cleaned.ifBlank {
            deriveNameFromUrl(url) ?: "download-${System.currentTimeMillis()}"
        }
        val ext = suffix?.trim()?.removePrefix(".")?.lowercase(Locale.getDefault())
        if (ext.isNullOrBlank()) return base
        return if (base.lowercase(Locale.getDefault()).endsWith(".$ext")) base else "$base.$ext"
    }

    /** 文件名里不能出现路径分隔符和 Windows/Android 非法字符。 */
    fun sanitizeFileName(raw: String): String =
        raw.trim().replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
}
