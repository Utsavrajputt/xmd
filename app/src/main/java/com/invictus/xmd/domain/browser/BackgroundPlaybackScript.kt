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

          // Trace for the debug log: who pauses the player, and what the page looked like then.
          var debug = false;
          try { debug = XmdMedia.debug(); } catch (e) {}
          var trace = function(text) {
            if (!debug) return;
            try { XmdMedia.log(String(text).slice(0, 380)); } catch (e) {}
          };
          if (debug) {
            // Read before install() overrides it, so the log shows what Android really reports.
            var realVisibility = Object.getOwnPropertyDescriptor(Document.prototype, 'visibilityState');
            var seen = function() {
              var v = realVisibility && realVisibility.get ? realVisibility.get.call(document) : '?';
              return 'vis=' + v + ' focus=' + document.hasFocus() + ' win=' + window.innerWidth + 'x' + window.innerHeight;
            };
            document.addEventListener('visibilitychange', function() { trace('visibilitychange ' + seen()); }, true);
            window.addEventListener('resize', function() { trace('resize ' + seen()); });
            ['play', 'playing', 'pause', 'waiting', 'ended', 'emptied'].forEach(function(n) {
              document.addEventListener(n, function(e) {
                var t = e.target || {};
                trace('event ' + n + ' at=' + Math.round((t.currentTime || 0) * 10) / 10 + ' ready=' + t.readyState + ' ' + seen());
              }, true);
            });
            try {
              var nativePause = HTMLMediaElement.prototype.pause;
              HTMLMediaElement.prototype.pause = function() {
                var stack = String(new Error().stack || '').split('\n').slice(2, 6).join(' | ')
                  .replace(/https?:\/\/[^\/\s)]+/g, '');
                trace('pause() called by ' + stack);
                return nativePause.apply(this, arguments);
              };
            } catch (e) {}
          }

          // Playback reports. Every frame has its own id, so an iframe player
          // is tracked separately from the page around it.
          var last = null;
          var fid = Math.random().toString(36).slice(2);
          var current = null;
          // Like Chrome, clips under 5 seconds (dings, previews of a tap sound) get no media controls.
          var MIN_SECONDS = 5;
          var isAudible = function(e) {
            return !e.paused && !e.ended && e.readyState > 2 && !e.muted && e.volume > 0 && !(e.duration < MIN_SECONDS);
          };
          var detached = [];
          var media = function() {
            return Array.prototype.slice.call(document.querySelectorAll('video,audio'))
              .concat(detached.filter(function(e) { return !e.isConnected; }));
          };
          var audible = function() {
            var m = media();
            for (var i = 0; i < m.length; i++) if (isAudible(m[i])) return true;
            return false;
          };
          // The player the notification controls: the audible one, else the last one that played.
          var player = function() {
            var m = media();
            for (var i = 0; i < m.length; i++) if (isAudible(m[i])) return m[i];
            return (current && (current.isConnected || detached.indexOf(current) >= 0)) ? current : (m[0] || null);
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
            var video = player();
            return JSON.stringify({
              w: (video && video.videoWidth) || 0,
              h: (video && video.videoHeight) || 0,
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
          var EVENTS = ['play', 'playing', 'pause', 'ended', 'emptied', 'volumechange', 'loadeddata', 'durationchange'];
          var onMedia = function(e) {
            var t = e.target;
            if ((e.type === 'play' || e.type === 'playing') && t && !t.muted && t.duration >= MIN_SECONDS) {
              current = t;
              // Titles and player buttons often appear a moment after playback starts.
              setTimeout(report, 1500);
            }
            report();
          };
          EVENTS.forEach(function(n) { document.addEventListener(n, onMedia, true); });
          if (installed) {
            try {
              var nativePlay = HTMLMediaElement.prototype.play;
              HTMLMediaElement.prototype.play = function() {
                if (!this.isConnected && detached.indexOf(this) < 0) {
                  var self = this;
                  detached.push(self);
                  if (detached.length > 8) detached.shift();
                  EVENTS.forEach(function(n) { self.addEventListener(n, onMedia); });
                }
                return nativePlay.apply(this, arguments);
              };
            } catch (e) {}
          }
          window.addEventListener('pagehide', function() {
            last = false;
            lastSent = null;
            try { XmdMedia.setPlayingFrame(fid, false, ''); } catch (e) {}
          });

          // Inline Picture-in-Picture: make the video (or the frame holding it) fill the window.
          var PIP_CSS = '[data-xmd-pip="video"]{position:fixed!important;left:0!important;top:0!important;' +
            'width:100vw!important;height:100vh!important;min-width:0!important;min-height:0!important;' +
            'max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;border:0!important;' +
            'transform:none!important;object-fit:contain!important;background:#000!important;' +
            'visibility:visible!important;opacity:1!important;z-index:2147483647!important}' +
            '[data-xmd-pip="chain"]{transform:none!important;filter:none!important;perspective:none!important;' +
            'contain:none!important;will-change:auto!important;clip-path:none!important;overflow:visible!important;' +
            'visibility:visible!important;opacity:1!important;z-index:2147483647!important}' +
            '[data-xmd-pip="hide"]{visibility:hidden!important}';
          var focused = null;
          var marked = [];
          var styled = [];
          var addStyle = function(root) {
            if (styled.indexOf(root) >= 0) return;
            styled.push(root);
            try {
              // Constructed sheets still work where the page's CSP forbids inline styles.
              var sheet = new CSSStyleSheet();
              sheet.replaceSync(PIP_CSS);
              root.adoptedStyleSheets = Array.prototype.slice.call(root.adoptedStyleSheets).concat([sheet]);
            } catch (e) {
              var style = document.createElement('style');
              style.textContent = PIP_CSS;
              (root.head || root).appendChild(style);
            }
          };
          var mark = function(el, value) { el.setAttribute('data-xmd-pip', value); marked.push(el); };
          var unfocus = function() {
            if (!focused) return;
            marked.forEach(function(el) { el.removeAttribute('data-xmd-pip'); });
            marked = [];
            focused = null;
            if (window.parent !== window) window.parent.postMessage({ __xmdPip: 'unfocus' }, '*');
          };
          var focus = function(el) {
            if (!el || !el.isConnected || focused === el) return;
            unfocus();
            focused = el;
            addStyle(el.getRootNode() === document ? document : el.getRootNode());
            mark(el, 'video');
            var node = el;
            while (node) {
              var parent = node.parentNode;
              if (!parent) break;
              var siblings = parent.children || [];
              for (var i = 0; i < siblings.length; i++) {
                var s = siblings[i];
                if (s !== node && !/^(HEAD|STYLE|SCRIPT|LINK)$/.test(s.tagName)) mark(s, 'hide');
              }
              if (parent === document) break;
              // A shadow root: carry on from its host, which lives in another style scope.
              if (parent.host) {
                node = parent.host;
                addStyle(node.getRootNode() === document ? document : node.getRootNode());
              } else {
                node = parent;
              }
              if (node !== el) mark(node, 'chain');
            }
            if (window.parent !== window) window.parent.postMessage({ __xmdPip: 'focus' }, '*');
          };
          // Set only while the app's own "pip" command passes through, so a page's ad frame can't ask to be enlarged.
          var pipExpected = false;
          window.addEventListener('message', function(e) {
            var d = e.data;
            if (!d || !d.__xmdPip) return;
            var frames = document.querySelectorAll('iframe,frame');
            for (var i = 0; i < frames.length; i++) {
              if (frames[i].contentWindow !== e.source) continue;
              e.stopImmediatePropagation();
              if (d.__xmdPip === 'unfocus') unfocus();
              else if (pipExpected) focus(frames[i]);
              return;
            }
          }, true);

          // Picture-in-Picture: some players (m.youtube.com) pause themselves in the small window, moments
          // after every play. While it is up their pause() does nothing; the app's own pause still works.
          var holding = false;
          var releaseAt = 0;
          var asked = false;
          var held = [];
          var hold = function(el) {
            holding = true;
            if (!el || held.indexOf(el) >= 0) return;
            held.push(el);
            if (held.length > 8) held.shift();
            var original = el.pause;
            el.pause = function() {
              if (!asked && (holding || Date.now() < releaseAt)) { trace('ignored a site pause() in Picture-in-Picture'); return; }
              return original.apply(this, arguments);
            };
          };
          // The site pauses once more while the window grows back, so let go a little later.
          var release = function() {
            if (holding) releaseAt = Date.now() + 2500;
            holding = false;
            // The page has its own layout back by then: report where the video is again.
            setTimeout(function() { queueRect(); }, 300);
          };

          // Where the picture is on screen (top page only: a frame can't know its own offset).
          var lastRect = '';
          var rectTimer = 0;
          var sendRect = function() {
            rectTimer = 0;
            if (holding || window !== window.top) return;
            var p = player();
            var value = '';
            if (p && p.tagName === 'VIDEO' && p.videoWidth && p.videoHeight) {
              var r = p.getBoundingClientRect();
              var fit = Math.min(r.width / p.videoWidth, r.height / p.videoHeight);
              var w = p.videoWidth * fit, h = p.videoHeight * fit;
              var x = r.left + (r.width - w) / 2, y = r.top + (r.height - h) / 2;
              if (w > 0 && h > 0 && x >= -1 && y >= -1 && x + w <= window.innerWidth + 1 && y + h <= window.innerHeight + 1) {
                value = [x, y, w, h, window.innerWidth].map(Math.round).join(',');
              }
            }
            if (value === lastRect) return;
            lastRect = value;
            try { XmdMedia.videoRect(fid, value); } catch (e) {}
          };
          var queueRect = function() { if (!rectTimer) rectTimer = setTimeout(sendRect, 150); };
          document.addEventListener('scroll', queueRect, { capture: true, passive: true });
          window.addEventListener('resize', queueRect);
          ['playing', 'loadeddata', 'resize'].forEach(function(n) { document.addEventListener(n, queueRect, true); });

          var run = function(cmd) {
            var p = player();
            trace('command ' + cmd + ' player=' + (p ? p.tagName : 'none'));
            if (cmd === 'hold') { hold(p); return; }
            if (cmd === 'release') { release(); return; }
            if (cmd === 'pip') { focus(p); return; }
            if (cmd === 'unpip') { unfocus(); return; }
            var call = function(action) {
              if (!handlers[action]) return false;
              try { handlers[action]({ action: action }); } catch (e) {}
              return true;
            };
            if (cmd === 'play') { if (p) { var r = p.play(); if (r && r.catch) r.catch(function(e) { trace('play() rejected ' + e); }); } else call('play'); }
            else if (cmd === 'pause') {
              // The app asked, so it goes through the hold; the hold itself stays for the next play.
              if (p) { asked = true; try { p.pause(); } finally { asked = false; } } else call('pause');
            }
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
            if (cmd === 'pip') pipExpected = true;
            else if (cmd === 'unpip') pipExpected = false;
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
