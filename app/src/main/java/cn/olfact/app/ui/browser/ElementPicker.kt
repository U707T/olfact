package cn.olfact.app.ui.browser

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.adblock.CosmeticRuleStore
import cn.olfact.core.uikit.dpF

/**
 * 「拦截网页元素」：在网页里点选一个元素，生成 CSS 选择器写进
 * [CosmeticRuleStore]，之后该站点每次加载都会把这些元素隐藏。
 *
 * 交互对齐原版：进入点选模式 → 手指划过时高亮当前元素 → 点一下选中 →
 * 弹窗显示自动生成的选择器（可改）→ 确认写入并立即生效。
 *
 * 用 `addJavascriptInterface` 而不是 `prompt()` 或轮询 `document.title`：
 * 前者会被 WebView 的 `onJsPrompt` 拦截成原生弹窗，后者会污染页面标题。
 * 桥只在选择器模式下临时挂载，选完立即 `removeJavascriptInterface`。
 */
object ElementPicker {

    private const val BRIDGE_NAME = "__olfactElementPicker"

    private var activeBridgeView: WebView? = null

    /** 点选态的常驻提示条：2 秒 toast 一闪就没了，用户会以为页面卡死（UI 复核）。 */
    private var hintBar: View? = null

    /** 当前页的渲染器 WebView（没有 WebView 时返回 null，调用方给出提示）。 */
    fun currentWebView(): WebView? = ActiveSurface.current?.view() as? WebView

    private val main = Handler(Looper.getMainLooper())

    /**
     * 进入点选模式。[onFinished] 在选择完成/取消后回调一次（用于恢复界面状态）。
     */
    fun start(context: Context, host: String, webView: WebView, onFinished: (() -> Unit)? = null) {
        val pageHost = host.takeIf { it.isNotBlank() } ?: run {
            Nav.toast("当前页面没有可拦截的站点")
            onFinished?.invoke()
            return
        }
        cancel()
        val bridge = object {
            @JavascriptInterface
            fun pick(selector: String) {
                // JS 桥回调在 WebView 的 JavaBridge 线程，弹窗必须回主线程。
                main.post { finishPicking(context, pageHost, webView, selector, onFinished) }
            }

            @JavascriptInterface
            fun cancel() {
                // 必须显式限定到 ElementPicker.cancel()：不限定的话会解析成这个匿名对象自己的
                // cancel()（最内层隐式接收者），main.post 里再 post 自己 → 主线程队列永不清空、
                // 页面点选状态也退不出去（审计 2026-12-22 P1）。
                main.post { ElementPicker.stopFromPage(onFinished) }
            }
        }
        activeBridgeView = webView
        runCatching { webView.addJavascriptInterface(bridge, BRIDGE_NAME) }
        webView.evaluateJavascript(PICKER_JS, null)
        showHintBar(context, webView, onFinished)
        Nav.toast("点一下要拦截的元素；双击取消")
    }

    private fun finishPicking(
        context: Context,
        host: String,
        webView: WebView,
        selector: String,
        onFinished: (() -> Unit)?
    ) {
        // 先撤桥与高亮：确认弹窗期间页面不能再被点到。
        runCatching { webView.evaluateJavascript(STOP_JS, null) }
        release()
        onFinished?.invoke()
        val corrected = selector.trim()
        if (corrected.isEmpty()) {
            Nav.toast("没有识别到可拦截的元素")
            return
        }
        val ctx = context.applicationContext
        if (CosmeticRuleStore.list(ctx, host).contains(corrected)) {
            Nav.toast("这个元素已经在拦截列表里了")
            return
        }
        Dialogs.input(
            context = context,
            title = "拦截网页元素（$host）",
            initial = corrected,
            hint = "CSS 选择器，例如 .banner 或 #ad-top",
            multiline = false
        ) { input ->
            val finalSelector = input.trim()
            if (finalSelector.isEmpty()) {
                Nav.toast("选择器不能为空")
                return@input
            }
            val added = runCatching { CosmeticRuleStore.add(ctx, host, finalSelector) }.getOrDefault(false)
            if (!added) {
                Nav.toast("规则无效或已存在")
                return@input
            }
            // 立即生效：把同一条规则注入当前页面，用户不用刷新就能看到元素消失。
            val css = CosmeticRuleStore.injectCss(ctx, host)
            if (!css.isNullOrBlank()) {
                val quoted = org.json.JSONObject.quote(css)
                webView.evaluateJavascript(
                    "(function(){var s=document.getElementById('olfact-cosmetic-pick');" +
                        "if(!s){s=document.createElement('style');s.id='olfact-cosmetic-pick';" +
                        "(document.head||document.documentElement).appendChild(s);}" +
                        "s.textContent=$quoted;})();",
                    null
                )
            }
            Nav.toast("已拦截该元素（$host）")
        }
    }

    /** 退出点选模式（页面导航 / 页面关闭 / 用户取消时调用）。 */
    fun cancel() {
        val view = activeBridgeView
        if (view != null) {
            runCatching { view.evaluateJavascript(STOP_JS, null) }
        }
        release()
    }

    private fun release() {
        hideHintBar()
        val view = activeBridgeView ?: return
        activeBridgeView = null
        runCatching { view.removeJavascriptInterface(BRIDGE_NAME) }
    }

    /** 顶部常驻提示条：说明当前处于点选态，并给一个 44dp 的「退出」。 */
    private fun showHintBar(context: Context, webView: WebView, onFinished: (() -> Unit)?) {
        hideHintBar()
        val root = webView.rootView as? android.view.ViewGroup ?: return
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(context.dpF(12f), 0, context.dpF(4f), 0)
            background = GradientDrawable().apply {
                cornerRadius = context.dpF(10f).toFloat()
                setColor(0xE6000000.toInt())
            }
        }
        bar.addView(TextView(context).apply {
            text = "点选要拦截的元素"
            setTextColor(android.graphics.Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        bar.addView(TextView(context).apply {
            text = "退出"
            setTextColor(0xFF8FE3C0.toInt())
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = android.view.Gravity.CENTER
            minimumWidth = context.dpF(56f)
            minimumHeight = context.dpF(44f)
            setPadding(context.dpF(10f), 0, context.dpF(10f), 0)
            setOnClickListener {
                // 与页面里双击取消同一条收尾路径（幂等）。
                stopFromPage(onFinished)
            }
        })
        root.addView(bar, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            context.dpF(44f)
        ).apply {
            gravity = android.view.Gravity.TOP
            topMargin = context.dpF(8f)
            marginStart = context.dpF(10f)
            marginEnd = context.dpF(10f)
        })
        hintBar = bar
    }

    private fun hideHintBar() {
        val bar = hintBar ?: return
        hintBar = null
        runCatching { (bar.parent as? android.view.ViewGroup)?.removeView(bar) }
    }

    /**
     * 页面里双击/调用桥的 cancel 后统一收尾：只做一次（没有活动点选时不再弹 toast）。
     * 与 [cancel] 分开是为了让桥方法只引用这一条路径，避免再次出现自递归。
     */
    private fun stopFromPage(onFinished: (() -> Unit)?) {
        val active = activeBridgeView != null
        cancel()
        if (!active) return
        Nav.toast("已退出元素拦截")
        onFinished?.invoke()
    }

    /**
     * 点选脚本：
     * - 捕获阶段拦 `touchstart/click`，避免页面自己的跳转/展开被触发；
     * - 手指划过时用一层 outline 高亮当前元素（不改页面布局，position:fixed 的描边层）；
     * - 用 `nth-of-type` 链生成稳定选择器，优先 `#id`、其次 `tag.class`。
     */
    private val PICKER_JS = """
        (function(){
          if (window.__olfactPicker) { return; }
          window.__olfactPicker = true;
          var last = null;
          function cssEscape(value) {
            if (window.CSS && CSS.escape) { try { return CSS.escape(value); } catch (e) {} }
            return String(value).replace(/[^a-zA-Z0-9_-]/g, function(c){ return '\\' + c; });
          }
          function selectorOf(el) {
            if (!el || el.nodeType !== 1) { return ''; }
            if (el.id) { return '#' + cssEscape(el.id); }
            var parts = [];
            while (el && el.nodeType === 1 && parts.length < 6) {
              var part = el.tagName.toLowerCase();
              if (el.id) { parts.unshift('#' + cssEscape(el.id)); break; }
              var cls = (typeof el.className === 'string') ? el.className.trim().split(/\s+/).filter(Boolean) : [];
              if (cls.length) {
                part += '.' + cls.slice(0, 2).map(cssEscape).join('.');
              }
              var parent = el.parentElement;
              if (parent) {
                var index = 1, sib = el;
                while ((sib = sib.previousElementSibling)) {
                  if (sib.tagName === el.tagName) { index++; }
                }
                part += ':nth-of-type(' + index + ')';
              }
              parts.unshift(part);
              el = el.parentElement;
            }
            return parts.join(' > ');
          }
          function outline(el, on) {
            if (!el || !el.style) { return; }
            if (on) {
              el.dataset.olfactOldOutline = el.style.outline || '';
              el.style.outline = '2px solid #3DCF9E';
              el.style.outlineOffset = '-2px';
            } else if (el.dataset.olfactOldOutline !== undefined) {
              el.style.outline = el.dataset.olfactOldOutline;
              delete el.dataset.olfactOldOutline;
            }
          }
          window.__olfactPickMove = function(event) {
            var el = document.elementFromPoint(event.clientX, event.clientY);
            if (!el || el === last) { return; }
            if (last) { outline(last, false); }
            last = el;
            outline(el, true);
          };
          window.__olfactPickClick = function(event) {
            var el = document.elementFromPoint(event.clientX, event.clientY);
            event.preventDefault();
            event.stopPropagation();
            // 双击 = 取消点选模式。单击要延迟 260ms 再提交：双击的第一击 detail 恒为 1，
            // 以前会立刻 pick() 弹确认框，第二击的“取消”永远到不了（UI 复核）。
            if (window.__olfactPickTimer) {
              clearTimeout(window.__olfactPickTimer);
              window.__olfactPickTimer = null;
              try { window.__olfactElementPicker.cancel(); } catch (e) {}
              return;
            }
            window.__olfactPickTimer = setTimeout(function() {
              window.__olfactPickTimer = null;
              if (last) { outline(last, false); last = null; }
              var selector = selectorOf(el);
              try { window.__olfactElementPicker.pick(selector); } catch (e) {}
            }, 260);
          };
          window.__olfactPickCancel = function() {
            try { window.__olfactElementPicker.cancel(); } catch (e) {}
          };
          document.addEventListener('touchmove', window.__olfactPickMove, true);
          document.addEventListener('mousemove', window.__olfactPickMove, true);
          document.addEventListener('click', window.__olfactPickClick, true);
          try { document.body.style.cursor = 'crosshair'; } catch (e) {}
        })();
    """.trimIndent()

    private val STOP_JS = """
        (function(){
          window.__olfactPicker = false;
          try { if (window.__olfactPickTimer) { clearTimeout(window.__olfactPickTimer); window.__olfactPickTimer = null; } } catch (e) {}
          try {
            document.removeEventListener('touchmove', window.__olfactPickMove, true);
            document.removeEventListener('mousemove', window.__olfactPickMove, true);
            document.removeEventListener('click', window.__olfactPickClick, true);
          } catch (e) {}
          try { document.body.style.cursor = ''; } catch (e) {}
        })();
    """.trimIndent()
}
