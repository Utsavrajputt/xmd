package com.invictus.xmd.domain.browser

/**
 * Document-start script (all frames) telling [PullRefreshGate] through the `XmdPull` bridge
 * whether the touched spot can be pulled to refresh.
 */
object PullRefreshScript {
    val SCRIPT = """
        (function(){
          if (window.__xmd_pull__) return;
          window.__xmd_pull__ = true;
          var report = function(s) { try { XmdPull.report(s); } catch (e) {} };

          // True if this element keeps a downward drag to itself.
          var holds = function(el, win) {
            var cs = win.getComputedStyle(el);
            var ta = cs.touchAction;
            if (ta && ta !== 'auto' && ta !== 'manipulation' && !/pan-y|pan-down/.test(ta)) return true;
            var doc = el.ownerDocument;
            if (el === doc.documentElement || el === doc.scrollingElement) return false;
            if (!/^(auto|scroll|overlay)${'$'}/.test(cs.overflowY) || el.scrollHeight <= el.clientHeight) return false;
            return el.scrollTop > 0 || (cs.overscrollBehaviorY || 'auto') !== 'auto';
          };

          var rootHolds = function(win) {
            var doc = win.document, html = doc.documentElement;
            var scroller = doc.scrollingElement || html;
            if (scroller.scrollTop > 0) return true;
            var cs = win.getComputedStyle(html);
            if ((cs.overscrollBehaviorY || 'auto') !== 'auto') return true;
            if (win !== win.top) return false;
            // overflow-y:hidden on the page itself turns refresh off, as in Chrome.
            var oy = cs.overflowY;
            if (oy === 'visible' && doc.body) oy = win.getComputedStyle(doc.body).overflowY;
            return oy === 'hidden';
          };

          var blocked = function(e) {
            if (e.touches.length > 1) return true;
            var path = e.composedPath ? e.composedPath() : [e.target];
            for (var i = 0; i < path.length; i++) {
              if (path[i].nodeType === 1 && holds(path[i], window)) return true;
            }
            if (rootHolds(window)) return true;
            // Same-origin frames: the scrollers around the frame count too.
            var win = window;
            try {
              while (win.frameElement) {
                var el = win.frameElement;
                win = win.parent;
                for (; el && el.nodeType === 1; el = el.parentElement) {
                  if (holds(el, win)) return true;
                }
                if (rootHolds(win)) return true;
              }
            } catch (x) {}
            return false;
          };

          var start = null;
          var options = { capture: true, passive: true };
          window.addEventListener('touchstart', function(e) {
            start = e;
            var no = true;
            try { no = blocked(e); } catch (x) { no = false; }
            report(no ? 'block' : 'start');
          }, options);
          window.addEventListener('touchmove', function(e) {
            var first = start;
            if (!first) return;
            start = null;
            // After dispatch, so the page's own preventDefault is visible.
            setTimeout(function() {
              report(first.defaultPrevented || e.defaultPrevented ? 'block' : 'allow');
            }, 0);
          }, options);
        })();
    """.trimIndent()
}
