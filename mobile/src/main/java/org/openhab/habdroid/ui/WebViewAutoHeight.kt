/*
 * Copyright (c) 2010-2024 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */

package org.openhab.habdroid.ui

import android.net.Uri
import android.util.Log
import android.util.LruCache
import android.webkit.WebView
import androidx.core.net.toUri
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Pure logic of the opt-in automatic height for sitemap Webview widgets.
 *
 * A page opts in with `<meta name="openhab-webview-height" content="auto">`. The page script
 * (see [SCRIPT]) then reports its content height in CSS pixels; this class turns it into a
 * view height while guarding against feedback loops.
 */
class WebViewAutoHeightPolicy(private val maxHeightPx: Int) {
    private var lastHeightPx = 0
    private var lastGrowth = 0
    private var consecutiveSameGrowth = 0

    var frozen = false
        private set

    val hasHeight get() = lastHeightPx > 0

    /** Returns the new height in physical pixels, or null if nothing should change. */
    fun onReportedHeight(cssPixels: Double, density: Float): Int? {
        if (frozen || cssPixels.isNaN() || cssPixels <= 0 || density <= 0) {
            return null
        }
        val px = minOf(ceil(cssPixels * density).toInt(), maxHeightPx)
        if (px == lastHeightPx) {
            return null
        }
        val growth = px - lastHeightPx
        if (lastHeightPx > 0 && growth > LOOP_TOLERANCE_PX) {
            consecutiveSameGrowth = if (abs(growth - lastGrowth) <= LOOP_TOLERANCE_PX) consecutiveSameGrowth + 1 else 1
            lastGrowth = growth
            if (consecutiveSameGrowth >= MAX_SAME_GROWTH_STEPS) {
                frozen = true
                Log.w(TAG, "Height grows by $growth px on every adjustment, freezing at $lastHeightPx px")
                return null
            }
        } else {
            consecutiveSameGrowth = 0
            lastGrowth = 0
        }
        lastHeightPx = px
        return px
    }

    fun reset() {
        lastHeightPx = 0
        lastGrowth = 0
        consecutiveSameGrowth = 0
        frozen = false
    }

    companion object {
        private val TAG = WebViewAutoHeightPolicy::class.java.simpleName
        const val LOOP_TOLERANCE_PX = 2
        const val MAX_SAME_GROWTH_STEPS = 5
        const val MAX_SCREENS = 4

        /** Reloading via the empty page is only needed (to avoid showing stale content) for another URL. */
        fun needsEmptyPageBeforeLoad(currentUrl: String?, newUrl: String?) = currentUrl != newUrl

        /** Origin rule (scheme://host[:port]) for the message listener, or null if the URL has none. */
        fun originOf(url: String): String? {
            val uri = url.toUri()
            val scheme = uri.scheme
            val host = uri.host
            if (scheme == null || host == null) {
                return null
            }
            return if (uri.port >= 0) "$scheme://$host:${uri.port}" else "$scheme://$host"
        }

        fun parseHeight(message: String?) = message?.trim()?.toDoubleOrNull()

        /**
         * Page side. Does nothing without the meta tag. Measures
         * `documentElement.getBoundingClientRect().height` (unlike `scrollHeight`, which never
         * drops below the viewport height, this can shrink again) with a 100 ms debounce, and
         * acknowledges the mode to the page via attribute and event.
         */
        const val SCRIPT = "(function(){" +
            "var m=document.querySelector('meta[name=\"openhab-webview-height\"]');" +
            "if(!m||m.content!=='auto'||window.__openhabAutoHeight){return;}" +
            "window.__openhabAutoHeight=true;" +
            "var t=null,last=-1;" +
            "function send(){t=null;var h=Math.ceil(document.documentElement.getBoundingClientRect().height);" +
            "if(h!==last){last=h;openhabWebviewHeight.postMessage(String(h));}}" +
            "function sched(){if(t===null){t=setTimeout(send,100);}}" +
            "new ResizeObserver(sched).observe(document.documentElement);" +
            "document.documentElement.setAttribute('data-openhab-webview-height','auto');" +
            "window.dispatchEvent(new Event('openhab-webview-height'));" +
            "send();" +
            "})();"

        const val JS_OBJECT_NAME = "openhabWebviewHeight"
    }
}

/** Last measured content height (CSS px) per URL, so a recycled row does not jump when coming back. */
object WebViewHeightCache {
    private val cache = LruCache<String, Int>(32)

    fun get(url: String): Int? = cache.get(url)

    fun put(url: String, cssPixels: Double) {
        cache.put(url, ceil(cssPixels).toInt())
    }
}

/**
 * Connects a [WebView] in a widget row with [WebViewAutoHeightPolicy]. Without the meta tag nothing
 * is installed in the page and the row keeps its sitemap height.
 */
class WebViewAutoHeightController(private val webView: WebView, private val onDefaultHeight: () -> Unit) {
    private val policy = WebViewAutoHeightPolicy(
        WebViewAutoHeightPolicy.MAX_SCREENS * webView.resources.displayMetrics.heightPixels
    )
    private var listenerOrigin: String? = null
    private var url: String? = null

    /** True once the page has reported a height, i.e. the row height is controlled by the page. */
    val isActive get() = policy.hasHeight

    val isSupported get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

    /** Call before every navigation to [newUrl]. */
    fun prepareFor(newUrl: String?, origin: String?) {
        if (newUrl != url) {
            policy.reset()
            onDefaultHeight()
            url = newUrl
            val cached = newUrl?.let { WebViewHeightCache.get(it) }
            if (cached != null) {
                applyHeight(cached * webView.resources.displayMetrics.density)
            }
        }
        if (!isSupported) {
            return
        }
        if (origin != listenerOrigin) {
            if (listenerOrigin != null) {
                WebViewCompat.removeWebMessageListener(webView, WebViewAutoHeightPolicy.JS_OBJECT_NAME)
                listenerOrigin = null
            }
            if (origin != null) {
                WebViewCompat.addWebMessageListener(
                    webView,
                    WebViewAutoHeightPolicy.JS_OBJECT_NAME,
                    setOf(origin),
                    ::onMessage
                )
                listenerOrigin = origin
            }
        }
    }

    /** Call from onPageFinished of the real page. */
    fun onPageFinished() {
        if (isSupported && listenerOrigin != null) {
            webView.evaluateJavascript(WebViewAutoHeightPolicy.SCRIPT, null)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun onMessage(
        view: WebView,
        message: WebMessageCompat,
        origin: Uri,
        isMainFrame: Boolean,
        proxy: JavaScriptReplyProxy
    ) {
        if (!isMainFrame) {
            return
        }
        val css = WebViewAutoHeightPolicy.parseHeight(message.data) ?: return
        val density = webView.resources.displayMetrics.density
        val px = policy.onReportedHeight(css, density) ?: return
        url?.let { WebViewHeightCache.put(it, css) }
        applyHeight(px.toFloat())
    }

    private fun applyHeight(px: Float) {
        val lp = webView.layoutParams ?: return
        val height = px.toInt()
        if (lp.height != height) {
            lp.height = height
            webView.layoutParams = lp
        }
    }
}

