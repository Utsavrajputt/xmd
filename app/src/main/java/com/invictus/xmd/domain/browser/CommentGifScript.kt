package com.invictus.xmd.domain.browser

/**
 * YouTube's website writes "GIFs are not supported on this device" in place of a GIF comment, although
 * its comment replies still carry the picture. This page script reads a copy of those replies and puts
 * the picture where the text was. It never changes a request or a reply, and does nothing elsewhere.
 */
object CommentGifScript {

    val ORIGINS = setOf("https://m.youtube.com", "https://www.youtube.com")

    fun isYoutubePage(url: String?): Boolean = ORIGINS.any { url?.startsWith("$it/") == true }

    val SCRIPT: String = """
        (function(){
          if (window.__xmdCommentGifs) return;
          if (!/(^|\.)youtube\.com/.test(location.hostname)) return;
          window.__xmdCommentGifs = true;
          var MARK = 'commentImageAttachmentViewModel';
          var FALLBACK = 'GIFs are not supported on this device';
          var records = [], texts = {}, shown = [];

          // Pictures are only loaded from Google's own image hosts.
          var safe = function(u) {
            return typeof u === 'string' &&
              /^https:\/\/([a-z0-9-]+\.)*(ytimg\.com|ggpht\.com|googleusercontent\.com)\//i.test(u);
          };
          var walk = function(node, visit) {
            if (!node || typeof node !== 'object') return;
            visit(node);
            for (var k in node) walk(node[k], visit);
          };
          // The largest size up to 480 px wide, otherwise the smallest one there is.
          var picture = function(attachment) {
            var best = null;
            var score = function(w) { return w <= 480 ? w : -w; };
            walk(attachment, function(o) {
              if (!safe(o.url)) return;
              var w = o.width || 0;
              if (!best || score(w) > score(best.w)) best = { url: o.url, w: w, h: o.height || 0 };
            });
            return best;
          };
          var read = function(data) {
            var entities = {}, links = [];
            walk(data, function(o) {
              if (o.entityKey && o.payload) entities[o.entityKey] = o.payload;
              if (o.commentKey && o.commentSurfaceKey) links.push(o);
            });
            var added = false;
            links.forEach(function(link) {
              var comment = (entities[link.commentKey] || {}).commentEntityPayload;
              var surface = (entities[link.commentSurfaceKey] || {}).commentSurfaceEntityPayload;
              var attachment = surface && surface.imageAttachmentViewModel &&
                surface.imageAttachmentViewModel[MARK];
              if (!comment || !attachment) return;
              var image = picture(attachment);
              var author = comment.author && comment.author.displayName;
              if (!image || !author) return;
              var props = comment.properties || {};
              var text = ((props.content && props.content.content) || '').trim() || FALLBACK;
              if (records.some(function(r) { return r.key === link.commentKey; })) return;
              records.push({ key: link.commentKey, author: author, time: props.publishedTime || '', text: text, image: image });
              texts[text] = true;
              added = true;
            });
            if (records.length > 500) records.splice(0, records.length - 500);
            // The page renders the reply a little after receiving it.
            if (added) [200, 800, 2000].forEach(function(ms) { setTimeout(function() { scan(document.body); }, ms); });
          };

          var occurrences = function(haystack, needle) { return haystack.split(needle).length - 1; };
          var recordFor = function(element, text) {
            var node = element.parentElement;
            for (var depth = 0; node && depth < 10; depth++, node = node.parentElement) {
              var all = node.textContent || '';
              // Reaching past this one comment would find a neighbour's author.
              if (occurrences(all, text) > 1) return null;
              var found = records.filter(function(r) { return r.text === text && all.indexOf(r.author) >= 0; });
              if (!found.length) continue;
              found.sort(function(a, b) {
                return (b.author.length - a.author.length) ||
                  ((all.indexOf(b.time) >= 0 ? 1 : 0) - (all.indexOf(a.time) >= 0 ? 1 : 0));
              });
              return found[0];
            }
            return null;
          };
          var restore = function(entry) {
            if (entry.img.parentNode) entry.img.parentNode.removeChild(entry.img);
            entry.element.style.display = '';
            entry.element.__xmdGif = false;
          };
          var show = function(element, text, record) {
            var img = document.createElement('img');
            img.alt = 'GIF';
            img.loading = 'lazy';
            img.referrerPolicy = 'no-referrer';
            img.style.cssText = 'display:block;width:100%;max-width:240px;height:auto;border-radius:12px;margin:4px 0';
            if (record.image.w && record.image.h) img.style.aspectRatio = record.image.w + ' / ' + record.image.h;
            var entry = { element: element, img: img, text: text };
            img.onerror = function() { restore(entry); element.__xmdGif = true; };
            img.src = record.image.url;
            element.__xmdGif = true;
            element.parentNode.insertBefore(img, element.nextSibling);
            // Keep a caption the author wrote; only the "not supported" notice is replaced.
            if (text === FALLBACK || (text.length < 80 && /GIF/.test(text))) element.style.display = 'none';
            shown.push(entry);
          };
          var check = function(textNode) {
            var value = (textNode.nodeValue || '').trim();
            if (!value) return;
            var element = textNode.parentElement;
            for (var up = 0; element && up < 3; up++, element = element.parentElement) {
              var text = (element.textContent || '').trim();
              if (!texts.hasOwnProperty(text)) continue;
              if (element.__xmdGif || !element.parentNode) return;
              var record = recordFor(element, text);
              if (record) show(element, text, record);
              return;
            }
          };
          var scan = function(root) {
            if (!root || !records.length) return;
            // The page reuses elements: take the picture away once its text is gone.
            shown = shown.filter(function(entry) {
              if (entry.element.isConnected && (entry.element.textContent || '').trim() === entry.text) return true;
              restore(entry);
              return false;
            });
            if (root.nodeType === 3) { check(root); return; }
            var walker = document.createTreeWalker(root, 4);
            var nodes = [], next;
            while ((next = walker.nextNode())) nodes.push(next);
            nodes.forEach(check);
          };

          var pending = [], queued = false;
          new MutationObserver(function(mutations) {
            if (!records.length) return;
            mutations.forEach(function(m) {
              if (m.type === 'characterData') pending.push(m.target);
              else for (var i = 0; i < m.addedNodes.length; i++) pending.push(m.addedNodes[i]);
            });
            if (queued) return;
            queued = true;
            setTimeout(function() {
              var batch = pending;
              pending = [];
              queued = false;
              batch.forEach(function(n) { if (n.isConnected) scan(n); });
            }, 250);
          }).observe(document, { childList: true, subtree: true, characterData: true });

          var wanted = function(url) { return /\/youtubei\/v1\/(next|browse)/.test(String(url)); };
          var handle = function(body) {
            if (body && body.indexOf(MARK) >= 0) try { read(JSON.parse(body)); } catch (e) {}
          };
          var nativeFetch = window.fetch;
          if (nativeFetch) window.fetch = function(input) {
            var result = nativeFetch.apply(this, arguments);
            try {
              if (wanted((input && input.url) || input)) {
                result.then(function(r) { return r.clone().text(); }).then(handle, function() {});
              }
            } catch (e) {}
            return result;
          };
          var open = XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open = function(method, url) {
            if (wanted(url)) this.addEventListener('load', function() {
              try {
                if (this.responseType === 'json') handle(JSON.stringify(this.response));
                else if (!this.responseType || this.responseType === 'text') handle(this.responseText);
              } catch (e) {}
            });
            return open.apply(this, arguments);
          };
        })();
    """.trimIndent()
}
