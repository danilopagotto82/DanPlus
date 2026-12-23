package com.nuvio.tv.ui.components

import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.nuvio.tv.data.trailer.OfficialTrailerEmbed
import kotlinx.coroutines.delay

/** Exclusive, visible surface. The IFrame renders its own controls, branding and ads. */
@Composable
internal fun OfficialYouTubeTrailerSurface(
    videoId: String,
    admitted: (Boolean, Boolean) -> Boolean,
    authorized: () -> Boolean,
    onFinished: (failed: Boolean) -> Unit,
    onMoveToClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentAdmission by rememberUpdatedState(admitted)
    val currentAuthorized by rememberUpdatedState(authorized)
    val currentFinished by rememberUpdatedState(onFinished)
    val moveToClose by rememberUpdatedState(onMoveToClose)
    val minimum = with(LocalDensity.current) { 200.dp.roundToPx() }
    val player = remember(videoId) { OfficialWebViewState() }
    val finish: (Boolean) -> Unit = { failed ->
        if (!player.finished) {
            player.finished = true
            player.view?.onPause()
            player.view?.stopLoading()
            currentFinished(failed)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val origin = OfficialTrailerEmbed.origin(context.packageName)
            val html = OfficialTrailerEmbed.document(videoId, context.packageName, muted = false)
            WebView(context).apply {
                player.view = this
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                setBackgroundColor(android.graphics.Color.BLACK)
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
                webChromeClient = android.webkit.WebChromeClient()
                setOnKeyListener { _, code, event ->
                    when {
                        code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE -> {
                            if (event.action == KeyEvent.ACTION_UP) finish(false)
                            true
                        }
                        // MENU gives a reliable route out even when iframe controls hold directional focus.
                        code == KeyEvent.KEYCODE_MENU -> {
                            if (event.action == KeyEvent.ACTION_UP) moveToClose()
                            true
                        }
                        else -> false
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.isForMainFrame || !request.url.scheme.equals("https", ignoreCase = true)

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (player.view === view && request.isForMainFrame) finish(true)
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        if (player.view === view && request.isForMainFrame) finish(true)
                    }
                }
                val visibleRect = Rect()
                player.canAutoplay = {
                    val visible = isShown && windowVisibility == View.VISIBLE && getGlobalVisibleRect(visibleRect) &&
                        OfficialTrailerEmbed.visible(width, height, visibleRect.width(), visibleRect.height(), minimum)
                    currentAdmission(hasWindowFocus(), visible)
                }
                val start = ViewTreeObserver.OnPreDrawListener {
                    val admittedNow = player.canAutoplay?.invoke() == true
                    when {
                        player.finished -> Unit
                        !currentAuthorized() -> finish(false)
                        player.loaded && !admittedNow -> finish(false)
                        !player.loaded && admittedNow && origin != null && html != null -> {
                            player.loaded = true
                            loadDataWithBaseURL("$origin/", html, "text/html", "UTF-8", null)
                        }
                    }
                    true
                }
                val focus = ViewTreeObserver.OnWindowFocusChangeListener {
                    if (player.loaded && !it) finish(false)
                }
                val observer = viewTreeObserver
                observer.addOnPreDrawListener(start)
                observer.addOnWindowFocusChangeListener(focus)
                player.detach = {
                    val activeObserver = if (observer.isAlive) observer else viewTreeObserver
                    if (activeObserver.isAlive) {
                        activeObserver.removeOnPreDrawListener(start)
                        activeObserver.removeOnWindowFocusChangeListener(focus)
                    }
                }
            }
        },
        onRelease = { view ->
            // Disposal is terminal: late WebView callbacks must not close a later selection.
            player.finished = true
            player.detach?.invoke()
            player.detach = null
            player.canAutoplay = null
            player.view = null
            view.stopLoading()
            view.onPause()
            view.removeAllViews()
            view.destroy()
        }
    )

    LaunchedEffect(player) {
        var elapsed = 0
        while (!player.finished) {
            if (!currentAuthorized() || player.loaded && player.canAutoplay?.invoke() != true) {
                finish(false)
                break
            }
            // No PLAYING signal within the startup window, including blocked/hidden windows.
            if (!player.playing && elapsed++ >= (if (player.blocked) 240 else 60)) {
                finish(true)
                break
            }
            if (player.loaded) player.view?.evaluateJavascript("window.dpState") { result ->
                if (player.view != null && !player.finished) when (result) {
                    "\"playing\"" -> player.playing = true
                    "\"ended\"" -> finish(false)
                    "\"error\"" -> finish(true)
                    "\"blocked\"" -> if (!player.blocked) {
                        player.blocked = true
                        player.view?.requestFocus()
                    }
                }
            }
            delay(250)
        }
    }
}

private class OfficialWebViewState {
    var view: WebView? = null
    var detach: (() -> Unit)? = null
    var canAutoplay: (() -> Boolean)? = null
    var loaded = false
    var finished = false
    var playing = false
    var blocked = false
}
