package android.view.inputmethod

/** Minimal InputMethodManager boundary used by BrowserView's post-tap keyboard recovery. */
class InputMethodManager {
    fun showSoftInput(view: android.webkit.WebView, flags: Int): Boolean = false
    companion object { const val SHOW_IMPLICIT = 1 }
}
