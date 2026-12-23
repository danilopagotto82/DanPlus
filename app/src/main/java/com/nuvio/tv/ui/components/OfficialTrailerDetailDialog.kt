package com.nuvio.tv.ui.components

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.R
import com.nuvio.tv.data.trailer.OfficialTrailerEmbed
import com.nuvio.tv.data.trailer.OfficialTrailerUiSelection
import com.nuvio.tv.ui.screens.ambient.LocalAmbientIdleController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

/**
 * R08 Shield LAB: a dedicated native window, official IFrame, no Compose AndroidView,
 * no overlapping backdrop, no player extraction, and no changes to owner or consent gates.
 * Previous surface remains available in the original R08 snapshot.
 */
@Composable
internal fun OfficialTrailerDetailDialog(
    selection: OfficialTrailerUiSelection,
    admitted: (windowVisible: Boolean, surfaceVisible: Boolean) -> Boolean,
    current: () -> Boolean,
    onFinished: (failed: Boolean) -> Unit
) {
    key(selection.owner, selection.candidate.id) {
        val context = LocalContext.current
        val ambient = LocalAmbientIdleController.current
        val currentAdmission by rememberUpdatedState(admitted)
        val currentAuthorization by rememberUpdatedState(current)
        val currentFinished by rememberUpdatedState(onFinished)
        val currentAmbient by rememberUpdatedState(ambient)
        val frame = remember(context, selection.owner, selection.candidate.id) {
            NativeOfficialTrailerFrame(
                context, selection,
                { focused, visible -> currentAdmission(focused, visible) },
                { currentAuthorization() },
                { currentAmbient?.onInteraction() },
                { failed -> currentFinished(failed) }
            )
        }
        DisposableEffect(frame) {
            frame.open()
            onDispose { frame.dispose() }
        }
        LaunchedEffect(frame) {
            while (!frame.finished) {
                frame.tick()
                delay(250)
            }
        }
        LaunchedEffect(frame, ambient) {
            ambient?.isShowing?.collect { showing -> if (showing) frame.finish(false) }
        }
    }
}

private class NativeOfficialTrailerFrame(
    private val context: Context,
    private val selection: OfficialTrailerUiSelection,
    private val admitted: (Boolean, Boolean) -> Boolean,
    private val authorized: () -> Boolean,
    private val onInteraction: () -> Unit,
    private val onFinished: (Boolean) -> Unit
) {
    private var dialog: Dialog? = null
    private var web: WebView? = null
    private var playHint: TextView? = null
    private var detach: (() -> Unit)? = null
    private var loaded = false
    private var playing = false
    private var blocked = false
    private var elapsed = 0
    private var inactiveHardwareSamples = 0
    private var disposed = false
    var finished = false
        private set
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + 0.5f).toInt()
    private fun visible(v: WebView): Boolean {
        val rect = Rect()
        return v.isShown && v.windowVisibility == View.VISIBLE && v.getGlobalVisibleRect(rect) &&
            OfficialTrailerEmbed.visible(v.width, v.height, rect.width(), rect.height(), dp(200))
    }
    private fun allowed(v: WebView): Boolean =
        authorized() && v.isAttachedToWindow && admitted(v.hasWindowFocus(), visible(v))

    fun open() {
        if (finished || disposed || !authorized()) { finish(false); return }
        val html = OfficialTrailerEmbed.document(selection.candidate.id, context.packageName, muted = false)
        val origin = OfficialTrailerEmbed.origin(context.packageName)
        if (html == null || origin == null) { finish(true); return }
        try {
            val windowDialog = object : Dialog(context, android.R.style.Theme_Material_NoActionBar_Fullscreen) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    onInteraction()
                    return super.dispatchKeyEvent(event)
                }
            }
            dialog = windowDialog
            windowDialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            // Android requires this flag before content is attached. The WebView uses
            // the default native drawing layer instead of an intermediate Compose texture.
            windowDialog.window?.apply {
                addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
                setBackgroundDrawable(ColorDrawable(Color.BLACK))
            }
            windowDialog.setCancelable(true)
            windowDialog.setCanceledOnTouchOutside(false)
            windowDialog.setOnDismissListener { finish(false) }

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(-1, -1)
            }
            val v = WebView(context).apply {
                setBackgroundColor(Color.BLACK)
                overScrollMode = View.OVER_SCROLL_NEVER
                isFocusable = true
                isFocusableInTouchMode = true
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.mediaPlaybackRequiresUserGesture = false
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.isForMainFrame || !request.url.scheme.equals("https", ignoreCase = true)
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (web === view && request.isForMainFrame) finish(true)
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        if (web === view && request.isForMainFrame) finish(true)
                    }
                }
                setOnKeyListener { _, code, event ->
                    when (code) {
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                            if (event.action == KeyEvent.ACTION_UP) finish(false)
                            true
                        }
                        else -> false
                    }
                }
            }
            web = v
            // Native vertical layout: the footer is physically below the frame, never above it.
            root.addView(v, LinearLayout.LayoutParams(-1, 0, 1f))
            // No title, badge, metadata text or composited overlay on top of the official player.
            // Only show a native instruction outside the frame if YouTube itself blocks autoplay.
            val hint = TextView(context).apply {
                setText(R.string.official_youtube_press_play)
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(dp(12), 0, dp(12), 0)
                visibility = View.GONE
            }
            playHint = hint
            root.addView(hint, LinearLayout.LayoutParams(-1, -2))
            windowDialog.setContentView(root)
            val start = ViewTreeObserver.OnPreDrawListener {
                if (!finished && !disposed && web === v) {
                    when {
                        !authorized() -> finish(false)
                        loaded && !allowed(v) -> finish(false)
                        !loaded && allowed(v) && v.isHardwareAccelerated -> {
                            loaded = true
                            v.loadDataWithBaseURL("$origin/", html, "text/html", "UTF-8", null)
                        }
                    }
                }
                true
            }
            val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (loaded && !focused) finish(false)
            }
            val observer = v.viewTreeObserver
            observer.addOnPreDrawListener(start)
            observer.addOnWindowFocusChangeListener(focus)
            detach = {
                val currentObserver = if (observer.isAlive) observer else v.viewTreeObserver
                if (currentObserver.isAlive) {
                    currentObserver.removeOnPreDrawListener(start)
                    currentObserver.removeOnWindowFocusChangeListener(focus)
                }
            }
            windowDialog.show()
            windowDialog.window?.setLayout(-1,-1)
            v.requestFocus()
        } catch (_: Exception) { finish(true) }
    }

    fun tick() {
        if (finished || disposed) return
        val v = web ?: return
        if (!authorized() || loaded && !allowed(v)) { finish(false); return }
        if (!loaded && allowed(v) && !v.isHardwareAccelerated) {
            if (++inactiveHardwareSamples >= 8) { finish(true); return }
        } else inactiveHardwareSamples = 0
        if (!playing && elapsed++ >= (if (blocked) 240 else 60)) { finish(true); return }
        if (!loaded) return
        if (!v.isHardwareAccelerated) { finish(true); return }
        v.evaluateJavascript("window.dpState") { result ->
            if (finished || disposed || web !== v) return@evaluateJavascript
            when (result) {
                "\"playing\"" -> { playing = true; playHint?.visibility = View.GONE }
                "\"ended\"" -> finish(false)
                "\"error\"" -> finish(true)
                "\"blocked\"" -> if (!blocked) { blocked = true; playHint?.visibility = View.VISIBLE; v.requestFocus() }
            }
        }
    }

    fun finish(failed: Boolean) {
        if (finished || disposed) return
        finished = true
        web?.onPause()
        web?.stopLoading()
        onFinished(failed)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        finished = true
        detach?.invoke(); detach = null
        dialog?.setOnDismissListener(null)
        web?.let { v ->
            v.stopLoading()
            v.onPause()
            (v.parent as? ViewGroup)?.removeView(v)
            v.removeAllViews()
            v.destroy()
        }
        web = null
        playHint = null
        dialog?.dismiss()
        dialog = null
    }
}
