package com.invictus.xmd.domain.browser

import com.invictus.xmd.preferences.Settings

/**
 * Backs the "Background playback" browser setting ([Settings.backgroundPlaybackEnabled]).
 *
 * WebView itself doesn't stop audio/video just because the app is backgrounded
 * or the user switches away from the Browser tab -- what actually pauses
 * playback on most sites (YouTube included) is the site's *own* JS reacting
 * to the Page Visibility API: it sees `document.hidden` flip to true and a
 * `visibilitychange` event fire, and pauses itself. [script] neutralizes
 * that by making the page believe it's always visible.
 *
 * Injected from BrowserFragment's WebViewClient.onPageStarted (not
 * onPageFinished, like the old adblock cosmetic script) -- it has to land
 * before the page's own scripts run and read document.hidden or attach
 * their own visibilitychange listener, not after.
 *
 * The script also reports audible playback through the `XmdMedia` bridge so the
 * BackgroundPlaybackService notification only appears while media is really playing, along with the
 * title / artwork / next / previous it can offer. Commands from the notification come back through
 * `window.__xmdMediaCmd(frameId, command)`, relayed down to the frame that owns the player.
 *
 * Only a same-document override: doesn't grant a wake lock or start any
 * foreground service, so the WebView (and its audio) still only keeps
 * running as long as Android itself doesn't kill/suspend the app process
 * in the background -- same caveat as every other in-app-browser
 * implementation of this without a dedicated playback service.
 */
object BackgroundPlaybackScript {
    /** True when pages should believe they are visible and the window-hidden signal is swallowed. */
    fun active(): Boolean = Settings.backgroundPlaybackEnabled()

    fun script(): String = """
        (function(){
          if (window.__xmd_bg_playback__) return;
          window.__xmd_bg_playback__ = true;
          var swallow = function(e) {
            if (e && e.stopImmediatePropagation) e.stopImmediatePropagation();
          };
          var installed = false;
          var handlers = {};
          var report = function() {};
          // WebView has no Media Session API; without one, sites never hand over their next/previous handlers.
          var hookSession = function() {
            try {
              var ms = navigator.mediaSession;
              if (!ms) {
                ms = { metadata: null, playbackState: 'none', setActionHandler: function() {}, setPositionState: function() {} };
                Object.defineProperty(navigator, 'mediaSession', { configurable: true, get: function() { return ms; } });
                if (!window.MediaMetadata) window.MediaMetadata = function(i) {
                  i = i || {};
                  this.title = i.title || ''; this.artist = i.artist || ''; this.album = i.album || ''; this.artwork = i.artwork || [];
                };
              }
              var original = ms.setActionHandler.bind(ms);
              ms.setActionHandler = function(action, handler) {
                if (handler) handlers[action] = handler; else delete handlers[action];
                try { original(action, handler); } catch (e) {}
                setTimeout(function() { report(); }, 0);
              };
            } catch (e) {}
          };
          // Page-visibility override (what stops sites pausing in the background), applied when the setting is on.
          var install = function() {
            if (installed) return;
            installed = true;
            try {
              Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
              Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
            } catch (e) {}
            document.addEventListener('visibilitychange', swallow, true);
            document.addEventListener('webkitvisibilitychange', swallow, true);
            hookSession();
          };
          try { if (XmdMedia.enabled()) install(); } catch (e) {}

          // Playback reports. Every frame has its own id, so an iframe player
          // is tracked separately from the page around it.
          var last = null;
          var fid = Math.random().toString(36).slice(2);
          var current = null;
          var isAudible = function(e) {
            return !e.paused && !e.ended && e.readyState > 2 && !e.muted && e.volume > 0;
          };
          var audible = function() {
            var m = document.querySelectorAll('video,audio');
            for (var i = 0; i < m.length; i++) if (isAudible(m[i])) return true;
            return false;
          };
          // The player the notification controls: the audible one, else the last one that played.
          var player = function() {
            var m = document.querySelectorAll('video,audio');
            for (var i = 0; i < m.length; i++) if (isAudible(m[i])) return m[i];
            return (current && current.isConnected) ? current : (m[0] || null);
          };
          // Known player buttons only: a generic "next" link is usually pagination.
          var button = function(selector) {
            var list = document.querySelectorAll(selector);
            for (var i = 0; i < list.length; i++) {
              var b = list[i];
              if (!b.disabled && b.getAttribute('aria-disabled') !== 'true' && b.style.display !== 'none') return b;
            }
            return null;
          };
          var NEXT = '.ytp-next-button,[aria-label="Next video"],[aria-label="Next track"],.vjs-next-button,.jw-icon-next';
          var PREV = '.ytp-prev-button,[aria-label="Previous video"],[aria-label="Previous track"],.vjs-previous-button,.jw-icon-prev';
          var restartable = function(p) { return !!p && isFinite(p.duration) && p.duration > 0; };
          var meta = function() {
            var md = null;
            try { md = navigator.mediaSession && navigator.mediaSession.metadata; } catch (e) {}
            var art = '';
            try {
              if (md && md.artwork && md.artwork.length) art = md.artwork[md.artwork.length - 1].src;
              var p = player();
              if (!art && p && p.poster) art = p.poster;
              var og = document.querySelector('meta[property="og:image"]');
              if (!art && og) art = og.content;
              if (art) art = new URL(art, location.href).href;
            } catch (e) {}
            return JSON.stringify({
              t: String((md && md.title) || document.title || '').slice(0, 200),
              a: String((md && md.artist) || '').slice(0, 100),
              i: String(art || '').slice(0, 2000),
              n: !!(handlers.nexttrack || button(NEXT)),
              // A finite player can always be restarted, so "previous" stays available for it.
              p: !!(handlers.previoustrack || button(PREV) || restartable(player()))
            });
          };
          var lastSent = null;
          report = function() {
            var p = audible();
            if (p && !current) current = player();
            // Frames that never played have nothing to say beyond the first "not playing".
            var info = current ? meta() : '';
            var key = p + info;
            if (key === lastSent) return;
            lastSent = key;
            last = p;
            try { XmdMedia.setPlayingFrame(fid, p, info); } catch (e) {}
          };
          ['play', 'playing', 'pause', 'ended', 'emptied', 'volumechange', 'loadeddata', 'durationchange'].forEach(function(n) {
            document.addEventListener(n, function(e) {
              var t = e.target;
              if ((n === 'play' || n === 'playing') && t && !t.muted) {
                current = t;
                // Titles and player buttons often appear a moment after playback starts.
                setTimeout(report, 1500);
              }
              report();
            }, true);
          });
          window.addEventListener('pagehide', function() {
            last = false;
            lastSent = null;
            try { XmdMedia.setPlayingFrame(fid, false, ''); } catch (e) {}
          });

          var run = function(cmd) {
            var p = player();
            var call = function(action) {
              if (!handlers[action]) return false;
              try { handlers[action]({ action: action }); } catch (e) {}
              return true;
            };
            if (cmd === 'play') { if (p) { var r = p.play(); if (r && r.catch) r.catch(function() {}); } else call('play'); }
            else if (cmd === 'pause') { if (p) p.pause(); else call('pause'); }
            else if (cmd === 'next') { if (!call('nexttrack')) { var n = button(NEXT); if (n) n.click(); } }
            else if (cmd === 'prev') {
              // Like music apps: more than 3s in, restart the track; within 3s, go to the previous one
              // (or restart when there is none).
              if (restartable(p) && p.currentTime > 3) { p.currentTime = 0; return; }
              if (call('previoustrack')) return;
              var b = button(PREV);
              if (b) b.click(); else if (restartable(p)) p.currentTime = 0;
            }
          };
          // evaluateJavascript only reaches the top frame, so pass the command down to the owning frame.
          var route = function(target, cmd) {
            if (target === fid) { run(cmd); return; }
            for (var i = 0; i < window.frames.length; i++) {
              try { window.frames[i].postMessage({ __xmdMedia: cmd, to: target }, '*'); } catch (e) {}
            }
          };
          window.addEventListener('message', function(e) {
            var d = e.data;
            if (!d || !d.__xmdMedia || window.parent === window || e.source !== window.parent) return;
            e.stopImmediatePropagation();
            route(d.to, d.__xmdMedia);
          }, true);
          try { Object.defineProperty(window, '__xmdMediaCmd', { value: route }); } catch (e) {}
          report();
        })();
    """.trimIndent()
}
