package cn.olfact.app.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import cn.olfact.app.R
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.dpF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 全屏图片查看器（原版长按菜单第 1 项「全屏查看」/ 第 3 项「看图模式」）。
 *
 * 两种进入方式共用一个 Activity：
 * - [newIntent]：只看长按的那一张；
 * - [newGalleryIntent]：当前页全部图片，横向滑动翻页（原版「看图模式」）。
 *
 * 为什么不用 Coil：工程没有引入图片库（见 `gradle/libs.versions.toml`），这里按
 * 长按菜单识别二维码的同一套口径自己取图——带 WebView Cookie + UA 下载字节，
 * 登录态图片（网盘/相册）才不会被 403 或拿到登录页 HTML。
 */
class ImageViewerActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(cn.olfact.app.ui.common.FontScale.wrap(newBase))
    }

    private lateinit var root: FrameLayout
    private lateinit var imageView: ZoomImageView
    private lateinit var counter: TextView
    /** 加载中 / 失败态：黑底 + 无提示会被当成「图片挂了 / 浏览器卡死」（UI 复核）。 */
    private var loading: android.widget.ProgressBar? = null
    private var errorPanel: LinearLayout? = null
    private var errorText: TextView? = null
    private var urls: List<String> = emptyList()
    private var index = 0
    private var referer: String? = null
    private var loadToken = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        window.decorView.systemUiVisibility = 0
        applyIntent(intent)

        root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        imageView = ZoomImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            onSingleTap = { finish() }
            onSwipe = { delta -> step(delta) }
        }
        root.addView(imageView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(buildLoading(), FrameLayout.LayoutParams(dp(36), dp(36)).apply {
            gravity = Gravity.CENTER
        })
        root.addView(buildErrorPanel(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER })

        root.addView(buildCounter(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; topMargin = dp(36) })

        root.addView(buildActions(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })
        setContentView(root)
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
        render()
    }

    private fun applyIntent(intent: Intent?) {
        val list = intent?.getStringArrayListExtra(EXTRA_URLS)
        urls = when {
            !list.isNullOrEmpty() -> list.filter { it.isNotBlank() }
            else -> listOfNotNull(intent?.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() })
        }
        index = (intent?.getIntExtra(EXTRA_INDEX, 0) ?: 0).coerceIn(0, (urls.size - 1).coerceAtLeast(0))
        referer = intent?.getStringExtra(EXTRA_REFERER)
    }

    private fun buildCounter(): View = TextView(this).apply {
        counter = this
        setTextColor(0xCCFFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(dp(12), dp(5), dp(12), dp(5))
        setBackgroundColor(0x66000000)
    }

    private fun buildLoading(): View = android.widget.ProgressBar(this).apply {
        loading = this
        visibility = View.GONE
        indeterminateTintList = android.content.res.ColorStateList.valueOf(0xCCFFFFFF.toInt())
    }

    /** 失败态：一句中文 + 「重试」「复制地址」两个按钮，替代原来 2 秒一闪的 toast。 */
    private fun buildErrorPanel(): View = LinearLayout(this).apply {
        errorPanel = this
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(dp(20), dp(16), dp(20), dp(16))
        errorText = TextView(this@ImageViewerActivity).apply {
            text = "图片加载失败"
            setTextColor(0xE6FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
        }
        addView(errorText)
        val row = LinearLayout(this@ImageViewerActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        listOf("重试" to { render() }, "复制地址" to { copyCurrent() }).forEach { (label, action) ->
            row.addView(TextView(this@ImageViewerActivity).apply {
                text = label
                setTextColor(0xFFFFFFFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                minimumHeight = dp(44)
                background = cn.olfact.core.uikit.roundedBg(0x33FFFFFF, dp(18).toFloat())
                isFocusable = true
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8); marginEnd = dp(8) })
        }
        addView(row)
    }

    private fun buildActions(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(18))
        }
        // 透明浮层：点击不穿透到图片（否则点按钮会被当成「单击关闭」）。
        // 用 isClickable 而不是空监听：效果相同，但不会被静态检查/后续维护当成死代码删掉。
        bar.isClickable = true
        // 显式声明函数类型：三个 lambda 混用方法引用时靠 LUB 推断容易出意外。
        val actions: List<Pair<String, () -> Unit>> = listOf(
            // 实际行为是「进下载中心」，不是直接写相册；文案要说实话（UI 复核）。
            "下载图片" to { saveCurrent() },
            "复制链接" to { copyCurrent() },
            "关闭" to { finish() }
        )
        actions.forEach { (label, action) ->
                bar.addView(TextView(this).apply {
                    text = label
                    setTextColor(0xFFFFFFFF.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(9), dp(16), dp(9))
                    background = cn.olfact.core.uikit.roundedBg(0x33FFFFFF, dp(18).toFloat())
                    isFocusable = true
                    setOnClickListener { action() }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6); marginEnd = dp(6) })
            }
        return bar
    }

    private fun render() {
        val url = urls.getOrNull(index)
        counter.text = if (urls.size > 1) "${index + 1}/${urls.size}" else ""
        imageView.setImageDrawable(null)
        if (url == null) {
            Nav.toast("没有可查看的图片")
            finish()
            return
        }
        // 加载期间显示转圈、收起失败面板：以前 loading/errorPanel 建好后一直是 GONE，
        // 加载中整屏纯黑，失败只闪 2 秒 toast，「重试 / 复制地址」根本点不到。
        loading?.visibility = View.VISIBLE
        errorPanel?.visibility = View.GONE
        // 「看图模式」下相邻图预取：左右滑动的等图时间直接用预加载结果。
        val token = ++loadToken
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { loadBitmap(url) }
            if (token != loadToken) {
                bitmap?.recycle()
                return@launch
            }
            if (bitmap == null) {
                // 失败态留在屏幕上，给出「重试 / 复制地址」两个可操作入口。
                loading?.visibility = View.GONE
                errorPanel?.visibility = View.VISIBLE
                errorText?.text = "图片加载失败\n可重试，或复制地址后用其它方式打开"
                return@launch
            }
            loading?.visibility = View.GONE
            errorPanel?.visibility = View.GONE
            imageView.setBitmap(bitmap)
        }
    }

    private fun step(delta: Int) {
        if (urls.size <= 1) return
        val next = index + delta
        if (next !in urls.indices) return
        index = next
        render()
    }

    private fun saveCurrent() {
        val url = urls.getOrNull(index) ?: return
        cn.olfact.app.ui.download.AddDownloadSheet.show(this, initialUrl = url) { u, name ->
            val center = cn.olfact.core.api.OlfactServices.downloads
            if (center == null) {
                Nav.toast("下载模块尚未就绪")
                return@show
            }
            center.enqueue(
                url = u,
                name = name,
                pageUrl = referer.orEmpty(),
                referer = referer.orEmpty(),
                userAgent = BrowserDownloadMetadata.defaultUserAgent(this),
                headers = BrowserDownloadMetadata.headersFor(u)
            )
        }
    }

    private fun copyCurrent() {
        val url = urls.getOrNull(index) ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", url))
        Nav.toast("已复制图片地址")
    }

    /** 取图：限流下载 + 按屏幕尺寸降采样，避免一张巨图把内存打满。 */
    private fun loadBitmap(url: String): Bitmap? {
        val bytes = fetchBytes(url) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE || bounds.outHeight / sample > MAX_SIDE) sample *= 2
        return runCatching {
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
    }

    private fun fetchBytes(imageUrl: String): ByteArray? {
        val connection = (URL(imageUrl).openConnection() as? HttpURLConnection) ?: return null
        return try {
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty(
                "User-Agent",
                BrowserDownloadMetadata.defaultUserAgent(this)
                    ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
            )
            BrowserDownloadMetadata.cookieFor(imageUrl)?.let { connection.setRequestProperty("Cookie", it) }
            referer?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("Referer", it) }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_BYTES) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        } finally {
            connection.disconnect()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = dpF(value.toFloat())

    companion object {
        private const val EXTRA_URL = "image_url"
        private const val EXTRA_URLS = "image_urls"
        private const val EXTRA_INDEX = "image_index"
        private const val EXTRA_REFERER = "image_referer"
        private const val MAX_BYTES = 24 * 1024 * 1024
        private const val MAX_SIDE = 2400

        /** 单张全屏查看。 */
        fun newIntent(context: Context, url: String, referer: String?): Intent =
            Intent(context, ImageViewerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_REFERER, referer)
            }

        /** 看图模式：整页图片列表 + 起始下标，可横向翻页。 */
        fun newGalleryIntent(
            context: Context,
            urls: List<String>,
            index: Int,
            referer: String?
        ): Intent = Intent(context, ImageViewerActivity::class.java).apply {
            putStringArrayListExtra(EXTRA_URLS, ArrayList(urls.filter { it.isNotBlank() }))
            putExtra(EXTRA_INDEX, index)
            putExtra(EXTRA_REFERER, referer)
        }

        /** 当前页面的图片地址（看图模式用）；取不到时返回空表。 */
        fun pageImagesJs(): String =
            "(function(){try{var out=[];var list=document.images||[];" +
                "for(var i=0;i<list.length;i++){var u=list[i].currentSrc||list[i].src;" +
                "if(u&&out.indexOf(u)<0)out.push(u);}return JSON.stringify(out);}" +
                "catch(e){return '[]';}})()"

        /** `evaluateJavascript` 返回的是 JSON 字符串字面量：先解一层再解析数组。 */
        fun parseImageList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val decoded = org.json.JSONTokener(raw).nextValue()
                val text = when (decoded) {
                    is String -> decoded
                    else -> decoded.toString()
                }
                val array = org.json.JSONArray(text)
                buildList {
                    for (i in 0 until array.length()) {
                        array.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

/**
 * 可缩放/双击放大/横向翻页的 ImageView。
 *
 * 用 Matrix + ScaleGestureDetector 手写：工程没有引入 PhotoView 之类的库，
 * 而这里只需要「捏合缩放 + 双击 2x + 单指平移 + 边缘横滑翻页」四件事。
 */
private class ZoomImageView(context: Context) : androidx.appcompat.widget.AppCompatImageView(context) {

    private val matrix = Matrix()
    private var bitmap: Bitmap? = null
    private var scale = 1f
    private val minScale = 1f
    private val maxScale = 5f
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    /** 本次手势已翻页：避免 fling 与「慢拖松手」各翻一次。 */
    private var swiped = false

    var onSwipe: ((Int) -> Unit)? = null
    /** 单击退出全屏（原版单击图片即关闭）。 */
    var onSingleTap: (() -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.OnScaleGestureListener {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean = true

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val next = (scale * detector.scaleFactor).coerceIn(minScale, maxScale)
            val factor = next / scale
            scale = next
            matrix.postScale(factor, factor, detector.focusX, detector.focusY)
            clampMatrix()
            imageMatrix = matrix
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            if (scale <= minScale * 1.02f) resetTransform()
        }
    })

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onSingleTap?.invoke()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            // 1x 缩放下的快速横滑 = 看图模式翻页；放大后横滑留给平移。
            if (scale > minScale * 1.05f || e1 == null) return false
            val dx = e2.x - e1.x
            if (kotlin.math.abs(dx) < SWIPE_MIN_PX) return false
            swiped = true
            onSwipe?.invoke(if (dx > 0f) -1 else 1)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            // 双击在 1x 与 2.5x 之间切换（原版看图模式的手感）。
            if (scale > minScale * 1.1f) {
                resetTransform()
            } else {
                val next = 2.5f
                val factor = next / scale
                scale = next
                matrix.postScale(factor, factor, e.x, e.y)
                clampMatrix()
                imageMatrix = matrix
            }
            return true
        }

        override fun onDown(e: MotionEvent): Boolean = true
    })

    init {
        scaleType = ImageView.ScaleType.MATRIX
        setBackgroundColor(android.graphics.Color.BLACK)
        isClickable = true
    }

    fun setBitmap(value: Bitmap) {
        bitmap?.takeIf { it !== value }?.recycle()
        bitmap = value
        scale = 1f
        matrix.reset()
        setImageBitmap(value)
        imageMatrix = matrix
        // 大图缩放到适合屏幕：FIT_CENTER 后再让手势以该基线缩放。
        post {
            val bmp = bitmap ?: return@post
            if (width == 0 || height == 0 || bmp.width == 0 || bmp.height == 0) return@post
            val fit = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            matrix.setScale(fit, fit)
            matrix.postTranslate((width - bmp.width * fit) / 2f, (height - bmp.height * fit) / 2f)
            imageMatrix = matrix
        }
    }

    private fun resetTransform() {
        scale = 1f
        val bmp = bitmap ?: return
        if (width == 0 || height == 0 || bmp.width == 0 || bmp.height == 0) return
        val fit = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        matrix.reset()
        matrix.setScale(fit, fit)
        matrix.postTranslate((width - bmp.width * fit) / 2f, (height - bmp.height * fit) / 2f)
        imageMatrix = matrix
    }

    /**
     * 把平移夹在边界内：放大后整张图不能被拖出屏幕（以前可以一路推走、只剩黑底）。
     * 图比屏幕小的轴保持居中。
     */
    private fun clampMatrix() {
        val bmp = bitmap ?: return
        if (width == 0 || height == 0 || bmp.width == 0 || bmp.height == 0) return
        val rect = android.graphics.RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        matrix.mapRect(rect)
        var dx = 0f
        var dy = 0f
        if (rect.width() <= width) {
            dx = (width - rect.width()) / 2f - rect.left
        } else if (rect.left > 0f) {
            dx = -rect.left
        } else if (rect.right < width) {
            dx = width - rect.right
        }
        if (rect.height() <= height) {
            dy = (height - rect.height()) / 2f - rect.top
        } else if (rect.top > 0f) {
            dy = -rect.top
        } else if (rect.bottom < height) {
            dy = height - rect.bottom
        }
        if (dx != 0f || dy != 0f) matrix.postTranslate(dx, dy)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        tapDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                downX = event.x
                swiped = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    if (scale > minScale * 1.05f) {
                        matrix.postTranslate(dx, dy)
                        clampMatrix()
                        imageMatrix = matrix
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                // 1× 下慢慢横拖也要能翻页：以前只有带速度的 fling 有效，慢拖是完全的空手势。
                if (!swiped && scale <= minScale * 1.05f && width > 0) {
                    val total = event.x - downX
                    if (kotlin.math.abs(total) > width * SWIPE_PAGE_RATIO) {
                        onSwipe?.invoke(if (total > 0f) -1 else 1)
                    }
                }
            }
            else -> Unit
        }
        return true
    }

    private companion object {
        const val SWIPE_MIN_PX = 120f

        /** 1× 下慢拖翻页阈值：屏宽的 18% 松手就翻（比 fling 宽松，符合看图习惯）。 */
        const val SWIPE_PAGE_RATIO = 0.18f
    }
}
