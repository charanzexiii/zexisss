package com.zexi.tv

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.text.TextUtils
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class PlayerActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    // Current playback URL and language-selection UI state
    private var currentUrl: String = ""
    private var langOptions: List<Pair<String, String>> = emptyList()
    private var langPanel: FrameLayout? = null
    private var langBtn: View? = null

    // Episode playlist (sent by the detail screen when an episode is opened)
    private var epUrls: List<String> = emptyList()
    private var epTitles: List<String> = emptyList()
    private var epIndex = -1
    private var nextPrompt: FrameLayout? = null
    private var autoStartNext = false
    private var epSeasons: List<Int> = emptyList()
    private var epNums: List<Int> = emptyList()
    private var epBtn: View? = null
    private var epPanel: FrameLayout? = null

    private val bottomMaskDp = 3
    private var baseHost: String? = null
    private var baseSegments: List<String> = emptyList()
    private var closing = false

    private var lastTapX = 0f
    private var lastTapY = 0f
    private var armed = false
    // Set to false to test whether the ad-killer / auto-tap is what stops playback
    private val enableAdKiller = true
    private var injecting = false
    private var retryCount = 0
    private val maxRetries = 10

    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }

    // Swipe gesture (left = brightness) + double-tap seek. No volume control in the movie player.
    private var brightnessLevel = 0.5f
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var swipeZone = 0        // 0 = none, 1 = brightness (left)
    private var edgeZone = 0         // zone where the finger went down
    private lateinit var brightnessBox: View
    private lateinit var seekBox: View
    private lateinit var lockBtn: View
    private lateinit var backBtn: View
    private var locked = false
    private var lockShield: FrameLayout? = null
    private var unlockBtn: View? = null
    private lateinit var brightnessBar: LevelBar
    private val uiHandler = Handler(Looper.getMainLooper())

    // ---- Overlay state -------------------------------------------------------------
    // pageControlsKnown   : the page told us (via ZxBridge) that it has its own controls
    // pageControlsVisible : the page's own controls (the "| |" button etc.) are on screen
    // swipeFlash          : brightness / volume bars shown briefly while swiping
    private var pageControlsKnown = false
    // Every frame that holds a <video> reports on its own; controls count as visible
    // when ANY frame says so (fixes frames overwriting each other's state).
    private val visibleFrames = mutableSetOf<String>()
    private val pageControlsVisible: Boolean get() = visibleFrames.isNotEmpty()
    private var swipeFlash = false
    private var lastWake = 0L

    /** Legacy timer, only used when the page's controls cannot be detected. */
    private val hideLevels = Runnable {
        brightnessBox.visibility = View.GONE
        seekBox.visibility = View.GONE
        lockBtn.visibility = View.GONE
        backBtn.visibility = View.GONE
    }
    private val endFlash = Runnable {
        swipeFlash = false
        applyOverlay()
    }
    private val hideUnlock = Runnable { unlockBtn?.visibility = View.GONE }

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    /** Called from JavaScript: tells us when the page's own player controls appear / disappear. */
    inner class ControlsBridge {
        /** Diagnostics from the injected script (silent). */
        @JavascriptInterface
        fun debug(msg: String) {
            Log.d("PlayerEpisodes", msg)
        }

        /** The page's <video> reached the end -> offer the next episode. */
        @JavascriptInterface
        fun onEnded() {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                showNextEpisodePrompt()
            }
        }

        @JavascriptInterface
        fun onControls(frameId: String, visible: Boolean) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!pageControlsKnown) {
                    pageControlsKnown = true
                    uiHandler.removeCallbacks(hideLevels)
                }
                if (visible) visibleFrames.add(frameId) else visibleFrames.remove(frameId)
                applyOverlay()
            }
        }
    }

    // JAVASCRIPT TO KILL AD OVERLAYS AND CLICK PLAY
    private val jsDestroyAdsAndPlay = """
        (function() {
            try {
                // 1. Remove all anchor tags that try to open new windows (ad links)
                // (only EXTERNAL links - the site's own links such as the episode list / Next must stay)
                var myHost = (location.hostname || '').replace(/^www\./, '');
                var links = document.getElementsByTagName('a');
                for (var i = links.length - 1; i >= 0; i--) {
                    var linkHost = '';
                    try { linkHost = new URL(links[i].href, location.href).hostname.replace(/^www\./, ''); } catch (e) {}
                    if (linkHost && linkHost !== myHost && links[i].parentNode) {
                        links[i].parentNode.removeChild(links[i]);
                    }
                }

                // 2. Remove invisible overlays that block touch events
                var elements = document.querySelectorAll('div, span');
                for (var j = 0; j < elements.length; j++) {
                    var el = elements[j];
                    // Never touch the site's own UI: anything with text, controls, links, video,
                    // or an episodes / player / menu style name (e.g. the Episodes drawer)
                    var nm = ((typeof el.className === 'string' ? el.className : '') + ' ' + (el.id || '')).toLowerCase();
                    if (/episode|season|drawer|panel|player|control|menu|sidebar|modal|quality|caption|subtitle/.test(nm)) continue;
                    if ((el.innerText || '').trim().length > 0) continue;
                    if (el.querySelector && el.querySelector('button, a, video, input, li, svg, img')) continue;
                    var style = window.getComputedStyle(el);
                    // If it's covering the screen and mostly invisible (opacity or transparent bg)
                    if (style.position === 'fixed' || style.position === 'absolute') {
                        if (parseFloat(style.opacity) < 0.1 || style.backgroundColor === 'rgba(0, 0, 0, 0)' || style.backgroundColor === 'transparent') {
                            if (parseInt(style.zIndex) > 10) {
                                el.style.pointerEvents = 'none'; // Make it click-through!
                                el.style.display = 'none'; // Or hide it
                            }
                        }
                    }
                }

                // 3. Try to find the play button or video and click/play it
                var vids = document.querySelectorAll('video');
                for (var k = 0; k < vids.length; k++) {
                    if (vids[k].readyState >= 2) {
                        vids[k].muted = false;
                        vids[k].play();
                    }
                }
                
                var playBtn = document.querySelector('.vjs-big-play-button, .play-button, [class*="big-play"], button[aria-label*="lay" i]');
                if (playBtn) playBtn.click();

                return 'cleaned_and_played';
            } catch (e) {
                return 'err:' + e;
            }
        })();
    """.trimIndent()


    // JAVASCRIPT TO HIDE SHARE BUTTON + BLOCK LONG-PRESS MENUS (runs on every page/frame)
    // + reports to the app whether the page's own player controls are visible.
    private val jsHideShareAndLock = """
        (function() {
            if (window.__lockInstalled) return;
            window.__lockInstalled = true;

            // 1. CSS: no text selection / callout, hide anything that looks like a share control
            var css = '*{-webkit-user-select:none!important;user-select:none!important;' +
                '-webkit-touch-callout:none!important;-webkit-tap-highlight-color:transparent!important;}' +
                '[aria-label*="share" i],[title*="share" i],[id*="share" i],' +
                '[class*="share" i],[data-testid*="share" i],[data-action*="share" i]{display:none!important;}';
            function addStyle() {
                var st = document.createElement('style');
                st.textContent = css;
                (document.head || document.documentElement).appendChild(st);
            }
            addStyle();

            // 2. JS: also hide buttons whose icon/label/text is "share"
            function hideShare() {
                try {
                    var nodes = document.querySelectorAll('button, a, div[role="button"], span[role="button"], [class*="btn"], [class*="icon"]');
                    for (var i = 0; i < nodes.length; i++) {
                        var el = nodes[i];
                        var t = ((el.getAttribute('aria-label') || '') + ' ' +
                                 (el.getAttribute('title') || '') + ' ' +
                                 (el.id || '') + ' ' +
                                 (typeof el.className === 'string' ? el.className : '') + ' ' +
                                 ((el.innerText || '').length < 20 ? el.innerText : '')).toLowerCase();
                        if (t.indexOf('share') !== -1) { el.style.setProperty('display', 'none', 'important'); continue; }
                        // Share icon SVG: three circles joined by lines (3 <circle> or 'share' in use/href)
                        var svg = el.querySelector && el.querySelector('svg');
                        if (svg) {
                            var h = (svg.innerHTML || '').toLowerCase();
                            if (h.indexOf('share') !== -1 || (svg.querySelectorAll('circle').length === 3 && svg.querySelectorAll('line, path').length >= 2)) {
                                el.style.setProperty('display', 'none', 'important');
                            }
                        }
                    }
                } catch (e) {}
            }
            hideShare();
            new MutationObserver(hideShare).observe(document.documentElement, {childList: true, subtree: true});
            setInterval(hideShare, 1000);

            // 2b. Messages from the native app (every frame passes them on to child iframes):
            //     {__zxSeek: seconds} -> seek the <video>
            //     {__zxWake: 1}       -> wake the player's own controls (as if the user moved over it)
            //     {__zxKill: 1}       -> hide invisible click-trap overlays in this frame
            function zxClean() {
                // Conservative: only remove big EXTERNAL link overlays (ad click-traps).
                // Never touch divs/spans - the player's own click layer often looks the same.
                try {
                    var myHost = (location.hostname || '').replace(/^www\./, '');
                    var links = document.querySelectorAll('a[href]');
                    for (var q = links.length - 1; q >= 0; q--) {
                        var el = links[q];
                        var lh = '';
                        try { lh = new URL(el.href, location.href).hostname.replace(/^www\./, ''); } catch (err) {}
                        if (!lh || lh === myHost) continue;
                        if ((el.innerText || '').trim().length > 0) continue;
                        var big = el.offsetWidth > window.innerWidth * 0.4 && el.offsetHeight > window.innerHeight * 0.4;
                        if (big && el.parentNode) el.parentNode.removeChild(el);
                    }
                } catch (err) {}
            }
            window.addEventListener('message', function(e) {
                var d = e.data;
                if (!d) return;
                if (typeof d.__zxKill !== 'undefined') {
                    zxClean();
                    var kf = document.querySelectorAll('iframe');
                    for (var k = 0; k < kf.length; k++) {
                        try { kf[k].contentWindow.postMessage(d, '*'); } catch (err) {}
                    }
                    return;
                }
                if (typeof d.__zxLock !== 'undefined') {
                    // Locked: hide everything on the page except the <video> itself (timeline, buttons,
                    // title...). Unlocked: remove that style again.
                    try {
                        var ls = document.getElementById('__zxLockStyle');
                        if (d.__zxLock) {
                            if (!ls) {
                                ls = document.createElement('style');
                                ls.id = '__zxLockStyle';
                                ls.textContent =
                                    '*:not(video):not(:has(video)) { visibility: hidden !important; }' +
                                    'video { visibility: visible !important; }' +
                                    'video::-webkit-media-controls { display: none !important; }';
                                (document.head || document.documentElement).appendChild(ls);
                            }
                        } else if (ls && ls.parentNode) {
                            ls.parentNode.removeChild(ls);
                        }
                    } catch (err) {}
                    var lf = document.querySelectorAll('iframe');
                    for (var m = 0; m < lf.length; m++) {
                        try { lf[m].contentWindow.postMessage(d, '*'); } catch (err) {}
                    }
                    return;
                }
                if (typeof d.__zxWake !== 'undefined') {
                    try {
                        var wv = document.querySelector('video');
                        var wt = (wv && wv.parentElement) || document.body;
                        ['mousemove', 'pointermove', 'mouseover'].forEach(function(n) {
                            try {
                                wt.dispatchEvent(new MouseEvent(n, {
                                    bubbles: true,
                                    clientX: window.innerWidth / 2,
                                    clientY: window.innerHeight / 2
                                }));
                            } catch (err) {}
                        });
                    } catch (err) {}
                    var wf = document.querySelectorAll('iframe');
                    for (var j = 0; j < wf.length; j++) {
                        try { wf[j].contentWindow.postMessage(d, '*'); } catch (err) {}
                    }
                    return;
                }
                if (typeof d.__zxSeek === 'undefined') return;
                try {
                    var v = document.querySelector('video');
                    if (v && isFinite(v.duration)) {
                        v.currentTime = Math.max(0, Math.min(v.duration, v.currentTime + d.__zxSeek));
                    }
                } catch (err) {}
                var fr = document.querySelectorAll('iframe');
                for (var i = 0; i < fr.length; i++) {
                    try { fr[i].contentWindow.postMessage(d, '*'); } catch (err) {}
                }
            });

            // 3. Block long-press / right-click context menus and selection
            var block = function(e) { e.preventDefault(); e.stopPropagation(); return false; };
            ['contextmenu', 'selectstart', 'dragstart'].forEach(function(ev) {
                document.addEventListener(ev, block, true);
            });
            // Stop long-press on <video> (Android WebView 'save/download' menu)
            document.addEventListener('touchstart', function(e) {
                if (e.target && e.target.tagName === 'VIDEO') { e.target.style.webkitTouchCallout = 'none'; }
            }, true);
            // Hide native 'Download' / 'PiP' / 'Cast' options on video elements
            function lockVideos() {
                var v = document.querySelectorAll('video');
                for (var i = 0; i < v.length; i++) {
                    v[i].setAttribute('controlsList', 'nodownload noremoteplayback');
                    v[i].setAttribute('disablePictureInPicture', 'true');
                    v[i].setAttribute('disableRemotePlayback', 'true');
                    v[i].oncontextmenu = function() { return false; };
                }
            }
            lockVideos();
            new MutationObserver(lockVideos).observe(document.documentElement, {childList: true, subtree: true});

            // 4. Report to the app whether the PLAYER'S OWN controls are visible, so the
            //    app's overlay shows / hides at the same moment.
            //    - each frame has its own id (several frames can hold a <video>)
            //    - changes are caught the moment they happen (DOM changes, transitions, touches)
            //    - while a fade runs, every frame is checked, so we switch at the half-way point
            var frameId = 'f' + Math.random().toString(36).slice(2);
            var lastReported = null;
            var raf = window.requestAnimationFrame
                ? function(f) { window.requestAnimationFrame(f); }
                : function(f) { setTimeout(f, 16); };

            // Control bars of well-known player skins (measured directly, most accurate)
            var BARS = '.vjs-control-bar, .jw-controlbar, .plyr__controls, .mejs__controls, ' +
                '.art-bottom, .dplayer-controller, .shaka-controls-button-panel';
            // Skins that mark the "controls hidden" state explicitly (used when no known bar exists)
            var HIDDEN_MARKS = '.jw-flag-user-inactive, .plyr--hide-controls, .vjs-controls-disabled';

            function inViewport(r) {
                return !(r.bottom <= 0 || r.right <= 0 || r.top >= window.innerHeight || r.left >= window.innerWidth);
            }
            // Half-way point of a fade: shown once it is more than 50% opaque
            function chainVisible(el) {
                var n = el;
                for (var i = 0; i < 12 && n && n.nodeType === 1; i++) {
                    var s = window.getComputedStyle(n);
                    if (s.display === 'none' || s.visibility === 'hidden' || parseFloat(s.opacity) < 0.5) return false;
                    n = n.parentElement;
                }
                return true;
            }
            function barShown(el) {
                var r = el.getBoundingClientRect();
                if (r.width < 40 || r.height < 8) return false;
                if (!inViewport(r)) return false;
                return chainVisible(el);
            }
            function smallShown(el) {
                var r = el.getBoundingClientRect();
                if (r.width < 4 || r.height < 4) return false;
                // ignore huge elements (player root / big overlay), we want the small buttons
                if (r.width > window.innerWidth * 0.6 && r.height > window.innerHeight * 0.6) return false;
                if (!inViewport(r)) return false;
                return chainVisible(el);
            }

            // true = controls visible, false = hidden, null = this frame has no player
            function compute() {
                if (!document.querySelector('video')) return (lastReported === true) ? false : null;

                var bars = document.querySelectorAll(BARS);
                if (bars.length) {
                    for (var b = 0; b < bars.length; b++) { if (barShown(bars[b])) return true; }
                    return false;
                }
                if (document.querySelector(HIDDEN_MARKS)) return false;

                // Unknown skin: look for a visible play / pause style button
                var nodes = document.querySelectorAll('button, [role="button"], [class*="play" i], [class*="pause" i], [aria-label], [title]');
                for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    var cls = (typeof el.className === 'string') ? el.className : ((el.className && el.className.baseVal) || '');
                    var t = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '') + ' ' + cls + ' ' + (el.id || '')).toLowerCase();
                    if (/(^|[^a-z])(play|pause)([^a-z]|${'$'})/.test(t) && smallShown(el)) return true;
                }
                return false;
            }

            function check() {
                try {
                    if (typeof ZxBridge === 'undefined') return;
                    var vis = compute();
                    if (vis === null) return;
                    if (vis !== lastReported) {
                        lastReported = vis;
                        ZxBridge.onControls(frameId, vis);
                    }
                } catch (err) {}
            }

            // One check per frame at most (cheap, used for DOM changes)
            var queued = false;
            function queueCheck() {
                if (queued) return;
                queued = true;
                raf(function() { queued = false; check(); });
            }

            // Check EVERY frame for a short time (used while a fade / slide is running)
            var burstUntil = 0, bursting = false;
            function burst(ms) {
                burstUntil = Math.max(burstUntil, Date.now() + (ms || 700));
                if (bursting) return;
                bursting = true;
                (function loop() {
                    check();
                    if (Date.now() < burstUntil) raf(loop); else bursting = false;
                })();
            }

            // a) DOM changes (class / style / hidden toggles, new nodes)
            try {
                new MutationObserver(queueCheck).observe(document.documentElement, {
                    attributes: true,
                    attributeFilter: ['class', 'style', 'hidden', 'aria-hidden'],
                    childList: true,
                    subtree: true
                });
            } catch (err) {}

            // b) fades / slides of the controls (ignore e.g. progress-bar width changes)
            var VISUAL_PROPS = /^(opacity|visibility|transform|bottom|top|height|display)${'$'}/;
            ['transitionstart', 'transitionrun'].forEach(function(ev) {
                document.addEventListener(ev, function(e) {
                    if (!e.propertyName || VISUAL_PROPS.test(e.propertyName)) burst(700);
                }, true);
            });
            ['transitionend', 'transitioncancel', 'animationstart', 'animationend'].forEach(function(ev) {
                document.addEventListener(ev, queueCheck, true);
            });

            // c) the user touching / moving over the player (that is what wakes the controls)
            ['touchstart', 'touchend', 'click', 'mousemove', 'pointermove'].forEach(function(ev) {
                document.addEventListener(ev, function() {
                    queueCheck();
                    burst(700);
                }, true);
            });

            // d) slow safety net for anything the events above missed
            setInterval(check, 250);

            // e) frame closing: make sure it no longer counts as "controls visible"
            window.addEventListener('pagehide', function() {
                try { if (lastReported === true) ZxBridge.onControls(frameId, false); } catch (err) {}
            });

            // 5. The round button in the TOP-RIGHT corner opens the page's EPISODES panel
            //    (same as tapping "EPISODES" in the bottom bar). Tapping it again closes it.
            var firing = false;

            function dbg(msg) {
                try { if (typeof ZxBridge !== 'undefined' && ZxBridge.debug) ZxBridge.debug(String(msg)); } catch (err) {}
            }

            function labelOf(el) {
                return ((el.innerText || el.textContent || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
            }

            // Collect elements from the document AND from open shadow roots
            function allNodes(root, out) {
                var list = root.querySelectorAll('*');
                for (var i = 0; i < list.length; i++) {
                    out.push(list[i]);
                    if (list[i].shadowRoot) allNodes(list[i].shadowRoot, out);
                }
                return out;
            }

            // The page's own EPISODES control (the one in the bottom bar).
            // Icon fonts add their ligature text ("expand_less episodes"), so match "contains".
            function findEpisodesBtn() {
                var nodes = allNodes(document, []);
                var best = null, bestTop = -1e9, bestLen = 1e9;
                for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    var tag = el.tagName;
                    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'HTML' || tag === 'BODY') continue;
                    var t = labelOf(el);
                    var aria = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '')).trim().toLowerCase();
                    var hit = (t.length <= 30 && t.indexOf('episode') !== -1) ||
                              (aria.length <= 30 && aria.indexOf('episode') !== -1);
                    if (!hit) continue;
                    var r = el.getBoundingClientRect();
                    if (r.width < 2 || r.height < 2) continue;
                    // several matches (e.g. a panel heading): prefer the lowest one = the control bar button;
                    // on a tie prefer the innermost one (later in document order)
                    if (r.top > bestTop + 2 || (Math.abs(r.top - bestTop) <= 2 && t.length <= bestLen)) {
                        best = el; bestTop = r.top; bestLen = t.length;
                    }
                }
                if (!best) return null;
                var c = best.closest && best.closest('button, [role="button"], a, [onclick], [tabindex]');
                if (c) return c;
                var n = best;
                for (var k = 0; k < 5 && n && n.nodeType === 1; k++) {
                    if (window.getComputedStyle(n).cursor === 'pointer') return n;
                    n = n.parentElement;
                }
                return best;
            }

            // Full pointer + mouse + click sequence, like a real tap
            function fireTap(el) {
                var r = el.getBoundingClientRect();
                var o = {
                    bubbles: true, cancelable: true, composed: true, view: window, button: 0,
                    clientX: r.left + r.width / 2, clientY: r.top + r.height / 2
                };
                firing = true;
                try {
                    ['pointerover', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(function(n) {
                        try {
                            var ev;
                            if (n.indexOf('pointer') === 0 && window.PointerEvent) {
                                o.pointerType = 'touch'; o.isPrimary = true;
                                ev = new PointerEvent(n, o);
                            } else {
                                ev = new MouseEvent(n, o);
                            }
                            el.dispatchEvent(ev);
                        } catch (err) {}
                    });
                } finally { firing = false; }
            }

            // Is this tap inside the top-right corner where the round button sits?
            function inCorner(e) {
                var pt = (e.changedTouches && e.changedTouches[0]) || (e.touches && e.touches[0]) || e;
                var x = pt.clientX, y = pt.clientY;
                if (typeof x !== 'number' || typeof y !== 'number') return false;
                var w = window.innerWidth, h = window.innerHeight;
                return x >= w - Math.max(70, w * 0.1) && y <= Math.max(70, h * 0.2);
            }

            ['pointerdown', 'pointerup', 'mousedown', 'mouseup', 'touchstart', 'touchend', 'click'].forEach(function(ev) {
                window.addEventListener(ev, function(e) {
                    if (firing) return;
                    try {
                        if (!inCorner(e)) return;
                        var eps = findEpisodesBtn();
                        if (!eps) return;          // no episodes control in this frame: leave the page alone
                        e.stopImmediatePropagation();
                        e.stopPropagation();
                        if (ev === 'click') {
                            e.preventDefault();
                            fireTap(eps);
                        }
                    } catch (err) { dbg('Episodes script error: ' + err); }
                }, {capture: true, passive: false});
            });

            // 6. Tell the app when a video finishes (media events do not bubble -> capture on document)
            (function() {
                var endSent = false;
                function endedNow() {
                    if (endSent) return;
                    endSent = true;
                    try { if (typeof ZxBridge !== 'undefined' && ZxBridge.onEnded) ZxBridge.onEnded(); } catch (err) {}
                }
                document.addEventListener('ended', function(e) {
                    if (e.target && e.target.tagName === 'VIDEO') endedNow();
                }, true);
                document.addEventListener('timeupdate', function(e) {
                    var v = e.target;
                    if (v && v.tagName === 'VIDEO' && isFinite(v.duration) && v.duration > 120 &&
                        v.duration - v.currentTime < 1.0) endedNow();
                }, true);
                document.addEventListener('seeked', function(e) {
                    var v = e.target;
                    if (v && v.tagName === 'VIDEO' && isFinite(v.duration) && v.duration - v.currentTime > 5) endSent = false;
                }, true);
            })();
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        val url = intent.getStringExtra("url") ?: return
        currentUrl = url

        // Language links sent by the detail screen (label + url pairs; blanks are skipped)
        val langUrls = intent.getStringArrayListExtra("langUrls") ?: arrayListOf()
        val langLabels = intent.getStringArrayListExtra("langLabels") ?: arrayListOf()
        epUrls = intent.getStringArrayListExtra("epUrls") ?: arrayListOf()
        epTitles = intent.getStringArrayListExtra("epTitles") ?: arrayListOf()
        epIndex = intent.getIntExtra("epIndex", -1)
        epSeasons = intent.getIntegerArrayListExtra("epSeasons") ?: arrayListOf()
        epNums = intent.getIntegerArrayListExtra("epNums") ?: arrayListOf()
        langOptions = langUrls.mapIndexedNotNull { i, u ->
            val label = langLabels.getOrNull(i)?.trim().orEmpty()
            if (u.isNotBlank() && label.isNotEmpty()) label to u else null
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        webView = findViewById(R.id.webView)
        webView.setBackgroundColor(Color.BLACK)

        if (bottomMaskDp > 0) {
            val px = (bottomMaskDp * resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val mask = View(this).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = false
                isFocusable = false
            }
            (webView.parent as ViewGroup).addView(
                mask,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px, Gravity.BOTTOM)
            )
        }

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.settings.javaScriptCanOpenWindowsAutomatically = false
        webView.settings.setSupportMultipleWindows(true)
        // Embedded players (iframes) usually need cookies and sometimes http sub-resources
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Some embed hosts refuse the default WebView user agent ("; wv" / "Version/x.x")
        webView.settings.userAgentString = webView.settings.userAgentString
            .replace("; wv", "")
            .replace(Regex(" Version/\\d+\\.\\d+"), "")
        // Debug: inspect this WebView from chrome://inspect (remove for release)
        WebView.setWebContentsDebuggingEnabled(true)

        // Lets the injected script tell us when the page's own controls show / hide
        webView.addJavascriptInterface(ControlsBridge(), "ZxBridge")

        setupLevelOverlay()

        // Disable native long-press (context menu, text selection, haptic)
        webView.isLongClickable = false
        webView.isHapticFeedbackEnabled = false
        webView.setOnLongClickListener { true }

        // Inject the share-hider into every page AND every iframe before it loads
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, jsHideShareAndLock, setOf("*"))
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        // Double-tap left side = -10s, right side = +10s (middle is left to the page)
        val doubleTap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = webView.width.toFloat()
                when {
                    e.x < w / 3f -> seekBySeconds(-10)
                    e.x > w * 2f / 3f -> seekBySeconds(10)
                }
                return false
            }
        })

        webView.setOnTouchListener { _, event ->
            if (injecting) return@setOnTouchListener false
            doubleTap.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTapX = event.x
                    lastTapY = event.y
                    downX = event.x
                    downY = event.y
                    lastY = event.y
                    swipeZone = 0
                    val w = webView.width.toFloat()
                    edgeZone = when {
                        event.x < w / 3f -> 1
                        else -> 0
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (swipeZone == 0 && edgeZone != 0) {
                        val dy = event.y - downY
                        val dx = event.x - downX
                        if (Math.abs(dy) > touchSlop * 2 && Math.abs(dy) > Math.abs(dx)) {
                            swipeZone = edgeZone
                            // Tell the page this touch is over, so it doesn't seek / click
                            val cancel = MotionEvent.obtain(event)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            webView.onTouchEvent(cancel)
                            cancel.recycle()
                        }
                    }
                    if (swipeZone != 0) {
                        val delta = (lastY - event.y) / (webView.height * 0.8f)
                        lastY = event.y
                        changeBrightness(delta)
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swipeZone != 0) {
                        swipeZone = 0
                        return@setOnTouchListener true
                    }
                    // Fallback only: when the page's controls can't be detected,
                    // a quick tap shows the controls and a second tap hides them.
                    // Normally the page shows/hides its own controls on touch and we just follow.
                    if (!pageControlsKnown &&
                        event.actionMasked == MotionEvent.ACTION_UP &&
                        Math.abs(event.x - downX) < touchSlop * 2 &&
                        Math.abs(event.y - downY) < touchSlop * 2 &&
                        event.eventTime - event.downTime < 350
                    ) {
                        if (lockBtn.visibility == View.VISIBLE) {
                            uiHandler.removeCallbacks(hideLevels)
                            hideLevels.run()
                        } else {
                            showOverlay()
                        }
                    }
                    if (enableAdKiller && event.actionMasked == MotionEvent.ACTION_UP && !armed) {
                        armed = true
                        Log.d("PlayerTap", "First user tap. Executing JS Ad Killer...")

                        // IMMEDIATELY run JS to destroy overlay before doing anything else
                        webView.evaluateJavascript("window.postMessage({__zxKill:1},'*');", null)
                        webView.evaluateJavascript(jsDestroyAdsAndPlay) { result ->
                            Log.d("PlayerTap", "JS Ad Killer Result: $result")
                            // After cleaning the page, start the physical tap loop just in case
                            webView.postDelayed(tapRunnable, 300)
                        }
                    }
                }
            }
            false
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(
                view: WebView?, url: String?, favicon: android.graphics.Bitmap?
            ) {
                Log.d("PlayerTap", "Page started: $url")
                armed = false
                retryCount = 0
                webView.removeCallbacks(tapRunnable)
                // New page: forget the old page's controls until the script reports again
                pageControlsKnown = false
                visibleFrames.clear()
                uiHandler.removeCallbacks(hideLevels)
                hideLevels.run()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?, request: WebResourceRequest?
            ): Boolean {
                if (request == null || !request.isForMainFrame) return false
                // Loader pages redirect automatically to the real player (often another
                // host/path). Only block navigations the user triggered (ad clicks etc.).
                if (request.isRedirect || !request.hasGesture()) {
                    Log.d("PlayerNav", "Allowed redirect: ${request.url}")
                    baseHost = null            // re-learn host in onPageFinished
                    baseSegments = emptyList()
                    return false
                }
                return shouldBlock(request.url)
            }

            override fun shouldInterceptRequest(
                view: WebView?, request: WebResourceRequest?
            ): WebResourceResponse? {
                val host = request?.url?.host?.lowercase()
                if (host != null && isAdHost(host)) {
                    return WebResourceResponse("text/plain", "utf-8", null)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun doUpdateVisitedHistory(
                view: WebView?, url: String?, isReload: Boolean
            ) {
                if (url != null) shouldBlock(Uri.parse(url))
            }

            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                Log.e("PlayerErr", "Load error ${error?.errorCode} ${error?.description} -> ${request?.url} (mainFrame=${request?.isForMainFrame})")
            }

            override fun onReceivedHttpError(
                view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?
            ) {
                Log.e("PlayerErr", "HTTP ${errorResponse?.statusCode} -> ${request?.url} (mainFrame=${request?.isForMainFrame})")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                Log.d("PlayerNav", "Page finished: $url")
                if (autoStartNext) {
                    autoStartNext = false
                    // press play in the middle of the screen for the user (stops once audio starts)
                    lastTapX = webView.width / 2f
                    lastTapY = webView.height / 2f
                    retryCount = 0
                    webView.postDelayed(tapRunnable, 2000)
                }
                view?.evaluateJavascript(jsHideShareAndLock, null)
                if (baseHost == null && url != null) {
                    val uri = Uri.parse(url)
                    if (uri.scheme == "http" || uri.scheme == "https") {
                        baseHost = normalizeHost(uri.host)
                        baseSegments = segments(uri)
                    }
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null || view == null) {
                    callback?.onCustomViewHidden(); return
                }
                customView = view
                customViewCallback = callback
                view.setBackgroundColor(Color.BLACK)
                findViewById<ViewGroup>(android.R.id.content).addView(
                    view,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                webView.visibility = View.INVISIBLE
            }

            override fun onHideCustomView() {
                val v = customView ?: return
                findViewById<ViewGroup>(android.R.id.content).removeView(v)
                customView = null
                webView.visibility = View.VISIBLE
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
            }

            override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                Log.d("PlayerConsole", "${m?.messageLevel()}: ${m?.message()} (${m?.sourceId()}:${m?.lineNumber()})")
                return super.onConsoleMessage(m)
            }

            override fun onCreateWindow(
                view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?
            ): Boolean {
                return false
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (epPanel != null) { closeEpisodesPanel(); return }
                if (nextPrompt != null) { dismissNextPrompt(); return }
                if (langPanel != null) { closeLanguagePanel(); return }
                if (locked) { revealUnlock(); return }
                if (customView != null) webView.webChromeClient?.onHideCustomView()
                else finish()
            }
        })

        loadEmbed(url)
    }

    /**
     * Embed links are meant to be shown inside an <iframe> on a host page (that is how they get a
     * parent origin / Referer). Loading them as the top-level page can leave them stuck on
     * "Loading". When [wrapInIframe] is true the link is shown in a tiny host page instead.
     * Use your own site as the base URL if you have one.
     */
    private val wrapInIframe = true
    private val wrapHosts = listOf("turboembed.com")   // other servers load normally
    // These players already draw their own -10s/+10s buttons, so we hide ours (double-tap still seeks)
    private var pageHasOwnSeek = false
    private val embedBaseUrl = "https://player.movieapp.local/"

    private fun loadEmbed(target: String) {
        val uri = Uri.parse(target)
        val isWeb = uri.scheme == "http" || uri.scheme == "https"
        val host = (uri.host ?: "").lowercase()
        val needsWrap = wrapHosts.any { host == it || host.endsWith(".$it") }
        pageHasOwnSeek = needsWrap
        if (!wrapInIframe || !isWeb || !needsWrap) {
            webView.loadUrl(target)
            return
        }
        val safe = TextUtils.htmlEncode(target)
        val html = "<!doctype html><html><head>" +
                "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
                "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}" +
                "iframe{position:absolute;top:0;left:0;width:100%;height:100%;border:0}</style>" +
                "</head><body><iframe src=\"$safe\" " +
                "allow=\"autoplay; fullscreen; encrypted-media; picture-in-picture\" " +
                "allowfullscreen referrerpolicy=\"origin\"></iframe></body></html>"
        webView.loadDataWithBaseURL(embedBaseUrl, html, "text/html", "utf-8", null)
    }

    // ------------------------------------------------ brightness / volume / seek

    private fun setupLevelOverlay() {
        val current = window.attributes.screenBrightness
        brightnessLevel = if (current >= 0f) current else try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (e: Exception) {
            0.5f
        }

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = webView.parent as ViewGroup

        fun makeBox(iconRes: Int, gravity: Int): Pair<LinearLayout, LevelBar> {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setGravity(Gravity.CENTER_HORIZONTAL)
                visibility = View.GONE
                isClickable = false
                isFocusable = false
            }
            box.addView(ImageView(this).apply { setImageResource(iconRes) },
                LinearLayout.LayoutParams(dp(28), dp(28)))
            val bar = LevelBar(this)
            box.addView(bar, LinearLayout.LayoutParams(dp(6), dp(150)).apply { topMargin = dp(12) })
            root.addView(box, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                gravity or Gravity.CENTER_VERTICAL
            ).apply {
                marginStart = dp(28)
                marginEnd = dp(28)
            })
            return Pair(box, bar)
        }

        val (bBox, bBar) = makeBox(R.drawable.ic_np_sun, Gravity.START)
        brightnessBox = bBox; brightnessBar = bBar
        brightnessBar.level = brightnessLevel

        // -10s / +10s buttons in the centre (the gap in the middle stays free for the site's own play button)
        fun makeSeekButton(seconds: Int): FrameLayout {
            val f = FrameLayout(this).apply {
                visibility = View.VISIBLE
                isClickable = true
                setOnClickListener {
                    seekBySeconds(seconds)
                    // keep the page's own controls (and so our overlay) awake
                    if (pageControlsKnown) wakePageControls(force = true) else showOverlay()
                }
            }
            f.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_np_replay)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                if (seconds > 0) scaleX = -1f
            }, FrameLayout.LayoutParams(dp(64), dp(64)))
            f.addView(android.widget.TextView(this).apply {
                text = "10"
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }, FrameLayout.LayoutParams(dp(64), dp(64)))
            return f
        }

        val seek = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        seek.addView(makeSeekButton(-10), LinearLayout.LayoutParams(dp(64), dp(64)))
        seek.addView(View(this), LinearLayout.LayoutParams(dp(150), dp(64)))
        seek.addView(makeSeekButton(10), LinearLayout.LayoutParams(dp(64), dp(64)))
        root.addView(seek, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        seekBox = seek

        // Lock button (top centre) - appears together with the other controls
        lockBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_np_unlock)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
            }
            setPadding(dp(11), dp(11), dp(11), dp(11))
            visibility = View.GONE
            isClickable = true
            contentDescription = "Lock screen"
            setOnClickListener { lockScreen() }
        }
        root.addView(lockBtn, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(16)
        })

        // Back arrow (top left) - appears together with the other controls
        backBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_np_back)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
            }
            setPadding(dp(11), dp(11), dp(11), dp(11))
            visibility = View.GONE
            isClickable = true
            contentDescription = "Back"
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        root.addView(backBtn, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.START).apply {
            topMargin = dp(16)
            marginStart = dp(16)
        })

        // Language button (top right) - only for movies that have several language links
        if (langOptions.size >= 2) {
            val btn = ImageView(this).apply {
                setImageResource(R.drawable.ic_np_language)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x66000000)
                }
                setPadding(dp(11), dp(11), dp(11), dp(11))
                visibility = View.GONE
                isClickable = true
                contentDescription = "Select language"
                setOnClickListener { showLanguagePanel() }
            }
            root.addView(btn, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(16)
                marginEnd = dp(16)
            })
            langBtn = btn
        }

        // Episodes button (top right) - TV shows only
        if (epUrls.size >= 2 && epIndex >= 0) {
            val b = android.widget.TextView(this).apply {
                text = "\u2630  Episodes"
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(16), 0, dp(16), 0)
                background = GradientDrawable().apply {
                    setColor(0x66000000)
                    cornerRadius = dp(23).toFloat()
                }
                visibility = View.GONE
                isClickable = true
                contentDescription = "Episodes"
                setOnClickListener { showEpisodesPanel() }
            }
            root.addView(b, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46), Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(16)
                marginEnd = dp(16)
            })
            epBtn = b
        }
    }

    private fun changeBrightness(delta: Float) {
        brightnessLevel = (brightnessLevel + delta).coerceIn(0.02f, 1f)
        val lp = window.attributes
        lp.screenBrightness = brightnessLevel
        window.attributes = lp
        brightnessBar.level = brightnessLevel
        onSwipeFeedback()
    }

    /**
     * While swiping: wake the page's own controls (they then show, and our overlay follows them)
     * and show the two bars so you can see the level. When the page's controls can't be
     * detected, fall back to showing the whole overlay on a timer.
     */
    private fun onSwipeFeedback() {
        if (!pageControlsKnown) {
            showOverlay()
            return
        }
        wakePageControls(force = false)
        swipeFlash = true
        uiHandler.removeCallbacks(endFlash)
        uiHandler.postDelayed(endFlash, PlayerUi.SWIPE_BARS_MS)
        applyOverlay()
    }

    /** Asks the page to show its own controls, as if the user touched / moved over the player. */
    private fun wakePageControls(force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastWake < 300) return
        lastWake = now
        webView.evaluateJavascript("window.postMessage({__zxWake:1},'*');", null)
    }

    /**
     * Single place that decides what is visible while the page reports its controls:
     *  - page controls visible  -> bars + -10s/+10s + lock + back + language all visible
     *  - page controls hidden   -> everything hidden (bars only while swiping)
     */
    private fun applyOverlay() {
        val show = pageControlsVisible && !locked
        val bars = show || (swipeFlash && !locked)
        brightnessBox.visibility = if (bars) View.VISIBLE else View.GONE
        seekBox.visibility = if (show && !pageHasOwnSeek) View.VISIBLE else View.GONE
        lockBtn.visibility = if (show) View.VISIBLE else View.GONE
        backBtn.visibility = if (show) View.VISIBLE else View.GONE
        langBtn?.visibility = if (show) View.VISIBLE else View.GONE
        epBtn?.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** Show the overlay: follows the page's controls when known, otherwise legacy 3-second timer. */
    private fun showOverlay() {
        if (pageControlsKnown) {
            applyOverlay()
            return
        }
        brightnessBox.visibility = View.VISIBLE
        seekBox.visibility = if (pageHasOwnSeek) View.GONE else View.VISIBLE
        lockBtn.visibility = View.VISIBLE
        backBtn.visibility = View.VISIBLE
        langBtn?.visibility = View.VISIBLE
        epBtn?.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideLevels)
        uiHandler.postDelayed(hideLevels, PlayerUi.AUTO_HIDE_MS)
    }

    // ------------------------------------------------------------ language picker

    /** Small dark panel on the right: "Select language" + one row per language. */
    private fun showLanguagePanel() {
        if (langPanel != null || langOptions.size < 2) return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { closeLanguagePanel() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF2181A20.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(8), dp(14), dp(8), dp(8))
            isClickable = true
        }
        card.addView(android.widget.TextView(this).apply {
            text = "Select language"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(12), 0, dp(12), dp(10))
        })
        for ((label, url) in langOptions) {
            val selected = url == currentUrl
            card.addView(android.widget.TextView(this).apply {
                text = if (selected) "\u2713   $label" else "      $label"
                setTextColor(if (selected) Color.parseColor("#F5D78E") else Color.WHITE)
                textSize = 15f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), 0)
                background = GradientDrawable().apply {
                    setColor(if (selected) 0x33FFFFFF else 0x14FFFFFF)
                    cornerRadius = dp(10).toFloat()
                }
                isClickable = true
                setOnClickListener {
                    closeLanguagePanel()
                    if (!selected) switchLanguage(url)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(6)
            })
        }
        scrim.addView(card, FrameLayout.LayoutParams(
            dp(240), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL
        ).apply { marginEnd = dp(24) })

        findViewById<ViewGroup>(android.R.id.content).addView(
            scrim, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        langPanel = scrim
    }

    private fun closeLanguagePanel() {
        langPanel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        langPanel = null
    }

    // ------------------------------------------------ next episode

    private fun hasNextEpisode(): Boolean =
        epIndex >= 0 && epIndex + 1 < epUrls.size && epUrls[epIndex + 1].isNotBlank()

    /** "Episode finished - play next?" card shown over the video. */
    private fun showNextEpisodePrompt() {
        if (!hasNextEpisode() || nextPrompt != null) return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val nextTitle = epTitles.getOrNull(epIndex + 1)?.takeIf { it.isNotBlank() } ?: "Next episode"

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(22), dp(28), dp(18))
            background = GradientDrawable().apply {
                setColor(0xEE111111.toInt())
                cornerRadius = dp(18).toFloat()
            }
        }
        card.addView(android.widget.TextView(this).apply {
            text = "Episode finished"
            setTextColor(0xFFB0B0B0.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
        })
        card.addView(android.widget.TextView(this).apply {
            text = nextTitle
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(16))
        })
        card.addView(android.widget.TextView(this).apply {
            text = "\u25B6   Play next episode"
            setTextColor(Color.BLACK)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(26), dp(12), dp(26), dp(12))
            background = GradientDrawable().apply {
                setColor(0xFFB8E62E.toInt())
                cornerRadius = dp(26).toFloat()
            }
            isClickable = true
            setOnClickListener { playNextEpisode() }
        })
        card.addView(android.widget.TextView(this).apply {
            text = "Not now"
            setTextColor(0xFFB0B0B0.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(14), dp(20), dp(6))
            isClickable = true
            setOnClickListener { dismissNextPrompt() }
        })

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            addView(card, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
        }
        findViewById<ViewGroup>(android.R.id.content).addView(
            scrim, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        nextPrompt = scrim
    }

    private fun dismissNextPrompt() {
        nextPrompt?.let { (it.parent as? ViewGroup)?.removeView(it) }
        nextPrompt = null
    }

    private fun playNextEpisode() {
        if (hasNextEpisode()) playEpisodeAt(epIndex + 1)
    }

    /** Switch the player to episode [index] of the playlist (next-episode card or episodes list). */
    private fun playEpisodeAt(index: Int) {
        if (index !in epUrls.indices || epUrls[index].isBlank()) return
        dismissNextPrompt()
        closeEpisodesPanel()
        val url = epUrls[index]

        // A direct video file (.mp4 / .m3u8 ...) plays in the native player, with the same playlist
        val directPath = url.substringBefore('?').substringBefore('#').lowercase()
        if (listOf(".mp4", ".m3u8", ".mkv", ".webm", ".mov", ".m4v").any { directPath.endsWith(it) }) {
            startActivity(Intent(this, NativePlayerActivity::class.java).apply {
                putExtra("title", epTitles.getOrNull(index)?.takeIf { it.isNotBlank() } ?: "")
                putExtra("url", url)
                putStringArrayListExtra("epUrls", ArrayList(epUrls))
                putStringArrayListExtra("epTitles", ArrayList(epTitles))
                putExtra("epIndex", index)
                putIntegerArrayListExtra("epSeasons", ArrayList(epSeasons))
                putIntegerArrayListExtra("epNums", ArrayList(epNums))
            })
            finish()
            return
        }

        epIndex = index
        currentUrl = url
        // new page: rebuild the navigation guard and tap logic from scratch
        baseHost = null
        baseSegments = emptyList()
        armed = false
        retryCount = 0
        webView.removeCallbacks(tapRunnable)
        autoStartNext = true
        loadEmbed(url)
    }

    /** Right-hand panel: season chips + every episode of the show; tap one to play it. */
    private fun showEpisodesPanel() {
        if (epPanel != null || epUrls.size < 2) return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun seasonOf(i: Int) = epSeasons.getOrNull(i) ?: 1
        fun numOf(i: Int) = epNums.getOrNull(i) ?: (i + 1)

        val seasons = epUrls.indices.map { seasonOf(it) }.distinct().sorted()
        var shown = seasonOf(epIndex)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { closeEpisodesPanel() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF2181A20.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(8), dp(14), dp(8), dp(8))
            isClickable = true
        }
        card.addView(android.widget.TextView(this).apply {
            text = "Episodes"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(12), 0, dp(12), dp(10))
        })

        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (seasons.size > 1) {
            card.addView(
                android.widget.HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(chipRow)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            )
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(
            android.widget.ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        fun rebuild() {
            chipRow.removeAllViews()
            if (seasons.size > 1) {
                for (sn in seasons) {
                    chipRow.addView(android.widget.TextView(this).apply {
                        text = "Season $sn"
                        setTextColor(Color.WHITE)
                        textSize = 13f
                        setPadding(dp(14), dp(7), dp(14), dp(7))
                        background = GradientDrawable().apply {
                            setColor(if (sn == shown) 0x55FFFFFF else 0x22FFFFFF)
                            cornerRadius = dp(16).toFloat()
                        }
                        isClickable = true
                        setOnClickListener { shown = sn; rebuild() }
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) })
                }
            }
            list.removeAllViews()
            for (i in epUrls.indices) {
                if (seasonOf(i) != shown) continue
                val current = i == epIndex
                list.addView(android.widget.TextView(this).apply {
                    text = if (current) "\u25B6   Episode ${numOf(i)}   (playing)" else "      Episode ${numOf(i)}"
                    setTextColor(if (current) Color.parseColor("#F5D78E") else Color.WHITE)
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), 0, dp(12), 0)
                    background = GradientDrawable().apply {
                        setColor(if (current) 0x33FFFFFF else 0x14FFFFFF)
                        cornerRadius = dp(10).toFloat()
                    }
                    isClickable = true
                    setOnClickListener {
                        if (current) closeEpisodesPanel() else playEpisodeAt(i)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                    topMargin = dp(6)
                })
            }
        }
        rebuild()

        scrim.addView(card, FrameLayout.LayoutParams(
            dp(300), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END
        ).apply {
            marginEnd = dp(16)
            topMargin = dp(16)
            bottomMargin = dp(16)
        })
        findViewById<ViewGroup>(android.R.id.content).addView(
            scrim, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        epPanel = scrim
    }

    private fun closeEpisodesPanel() {
        epPanel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        epPanel = null
    }

    /** Loads the other language's link in the same player. */
    private fun switchLanguage(url: String) {
        currentUrl = url
        // forget the old page so the navigation guard is rebuilt from the new link
        baseHost = null
        baseSegments = emptyList()
        armed = false
        retryCount = 0
        webView.removeCallbacks(tapRunnable)
        Toast.makeText(this, "Switching language\u2026", Toast.LENGTH_SHORT).show()
        loadEmbed(url)
    }

    // ------------------------------------------------------------ screen lock

    /** Locks the screen: a transparent shield swallows every touch until the unlock button is tapped. */
    private fun lockScreen() {
        if (locked) return
        locked = true
        uiHandler.removeCallbacks(hideLevels)
        uiHandler.removeCallbacks(endFlash)
        swipeFlash = false
        hideLevels.run()
        // hideLevels only covers bars / seek / lock / back: hide the rest too, so NOTHING is left on screen
        langBtn?.visibility = View.GONE
        epBtn?.visibility = View.GONE
        closeLanguagePanel()
        closeEpisodesPanel()
        dismissNextPrompt()
        // hide the site's own timeline / buttons too (only the video stays visible)
        webView.evaluateJavascript("window.postMessage({__zxLock:true},'*');", null)

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val unlock = ImageView(this).apply {
            setImageResource(R.drawable.ic_np_lock)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            setPadding(dp(11), dp(11), dp(11), dp(11))
            isClickable = true
            contentDescription = "Unlock screen"
            setOnClickListener { unlockScreen() }
        }
        val shield = FrameLayout(this).apply {
            isClickable = true
            isFocusable = true
            // Tapping anywhere toggles the unlock button: hidden -> show it, visible -> hide it
            setOnClickListener { toggleUnlock() }
        }
        shield.addView(unlock, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(16)
        })

        // Added to the activity's content so it also sits on top of the site's fullscreen video
        findViewById<ViewGroup>(android.R.id.content).addView(
            shield, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        lockShield = shield
        unlockBtn = unlock
        Toast.makeText(this, "Screen locked", Toast.LENGTH_SHORT).show()
        revealUnlock()
    }

    /** Tap on the locked screen: show the unlock button if hidden, hide it if showing. */
    private fun toggleUnlock() {
        val btn = unlockBtn ?: return
        if (btn.visibility == View.VISIBLE) {
            uiHandler.removeCallbacks(hideUnlock)
            btn.visibility = View.GONE
        } else {
            revealUnlock()
        }
    }

    /** Shows the unlock button for 3 seconds. */
    private fun revealUnlock() {
        unlockBtn?.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideUnlock)
        uiHandler.postDelayed(hideUnlock, PlayerUi.UNLOCK_BTN_MS)
    }

    private fun unlockScreen() {
        uiHandler.removeCallbacks(hideUnlock)
        lockShield?.let { (it.parent as? ViewGroup)?.removeView(it) }
        lockShield = null
        unlockBtn = null
        locked = false
        webView.evaluateJavascript("window.postMessage({__zxLock:false},'*');", null)
        showOverlay()
    }

    /** Asks every frame of the page to seek its <video> by [seconds]. */
    private fun seekBySeconds(seconds: Int) {
        webView.evaluateJavascript("window.postMessage({__zxSeek:$seconds},'*');", null)
    }

    private val tapRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!::webView.isInitialized) return
            if (audioManager.isMusicActive) return
            if (retryCount >= maxRetries) return

            retryCount++
            Log.d("PlayerTap", "Auto-tapping... #$retryCount")
            webView.evaluateJavascript("window.postMessage({__zxKill:1},'*');", null)
            sendSyntheticTap()

            webView.postDelayed(this, 400)
        }
    }

    private fun sendSyntheticTap() {
        if (!::webView.isInitialized) return
        injecting = true
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, lastTapX, lastTapY, 0)
        val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, lastTapX, lastTapY, 0)
        webView.dispatchTouchEvent(down)
        webView.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        injecting = false
    }

    private fun shouldBlock(uri: Uri): Boolean {
        val host = baseHost ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return scheme != "about"
        if (normalizeHost(uri.host) != host) {
            Log.d("PlayerNav", "Blocked other site: $uri")
            return true
        }
        val segs = segments(uri)
        val keep = maxOf(baseSegments.size - 2, 0)
        val stillPlayer = segs.size >= baseSegments.size &&
                segs.take(keep) == baseSegments.take(keep)
        if (!stillPlayer) {
            Log.d("PlayerNav", "Back arrow -> closing player")
            if (!closing) { closing = true; finish() }
            return true
        }
        return false
    }

    private val adHostParts = listOf(
        "doubleclick", "googlesyndication", "adservice", "popads", "popcash",
        "propellerads", "exoclick", "adsterra", "juicyads", "clickadu",
        "hilltopads", "onclickads", "monetag", "adcash", "trafficjunky"
    )

    private fun isAdHost(host: String): Boolean = adHostParts.any { host.contains(it) }
    private fun segments(uri: Uri): List<String> = uri.pathSegments.filter { it.isNotEmpty() }
    private fun normalizeHost(host: String?): String =
        (host ?: "").lowercase().removePrefix("www.")

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.removeCallbacks(tapRunnable)
            uiHandler.removeCallbacks(hideLevels)
            uiHandler.removeCallbacks(endFlash)
            uiHandler.removeCallbacks(hideUnlock)
            webView.destroy()
        }
        super.onDestroy()
    }
}