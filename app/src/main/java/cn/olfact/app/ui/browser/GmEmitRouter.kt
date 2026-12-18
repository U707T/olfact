package cn.olfact.app.ui.browser

/**
 * 把 GM 异步回包绑定到发起它的那个 WebView。
 *
 * `current` 是 Surface 当前真正持有的 WebView；换渲染进程后旧 View 的 emitter 即使已被
 * GmBridge 线程池排队，执行时也会因身份不再匹配而丢弃，不能注入新页面或别的标签。
 */
internal class GmEmitRouter<T : Any>(
    private val current: () -> T?,
    private val evaluate: (T, String) -> Unit,
    private val post: (() -> Unit) -> Unit = { it() }
) {
    fun emitterFor(owner: T): (String) -> Unit = { js ->
        post {
            val target = current()
            if (target === owner) evaluate(target, js)
        }
    }
}
