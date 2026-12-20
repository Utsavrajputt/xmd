(function () {
  'use strict';
  var NS = 'http://www.w3.org/2000/svg';
  var $ = function (id) { return document.getElementById(id); };

  var st = {
    cwd: '', items: [], readOnly: true, selected: new Set(),
    view: 'grid', sort: 'name', q: '', viewerList: [], viewerIdx: -1
  };

  // ---------------------------------------------------------------- helpers
  function enc(s) { return encodeURIComponent(s); }
  function join(dir, name) { return dir ? dir + '/' + name : name; }
  function pathFromHash() { try { return decodeURIComponent(location.hash.slice(1)); } catch (e) { return ''; } }
  function fmtSize(n) {
    if (n < 1024) return n + ' B';
    var u = ['KB', 'MB', 'GB', 'TB'], i = -1;
    do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
    return n.toFixed(n < 10 ? 1 : 0) + ' ' + u[i];
  }
  function fmtDate(ms) {
    if (!ms) return '';
    var d = new Date(ms);
    return d.toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });
  }
  function fmtSpeed(bps) { return fmtSize(bps) + '/s'; }
  function ext(name) { var i = name.lastIndexOf('.'); return i > 0 ? name.slice(i + 1).toLowerCase() : ''; }
  function store(k, v) { try { if (v === undefined) return localStorage.getItem(k); localStorage.setItem(k, v); } catch (e) { } return null; }

  function ic(id) {
    var s = document.createElementNS(NS, 'svg');
    s.setAttribute('class', 'ic');
    s.setAttribute('aria-hidden', 'true');
    var u = document.createElementNS(NS, 'use');
    u.setAttribute('href', '#i-' + id);
    s.appendChild(u);
    return s;
  }
  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  }

  var ARCHIVES = { zip: 1, rar: 1, '7z': 1, gz: 1, xz: 1, tar: 1, bz2: 1 };
  function kindOf(it) {
    if (it.type === 'dir') return 'dir';
    var m = it.mime || '';
    if (m.indexOf('image/') === 0) return 'image';
    if (m.indexOf('video/') === 0) return 'video';
    if (m.indexOf('audio/') === 0) return 'audio';
    if (ARCHIVES[ext(it.name)]) return 'archive';
    return 'file';
  }
  function hasThumb(it) {
    var k = kindOf(it);
    return (k === 'image' && it.mime !== 'image/svg+xml') || k === 'video' || k === 'audio';
  }
  function playable(it) { var k = kindOf(it); return (k === 'image' && it.mime !== 'image/svg+xml') || k === 'video' || k === 'audio'; }
  function iconName(k) { return k === 'dir' ? 'folder' : k; }

  var toastTimer = 0;
  function toast(msg, ms) {
    var t = $('toast');
    t.textContent = msg;
    t.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { t.hidden = true; }, ms || 3200);
  }
  function banner(msg, cls) {
    var b = $('banner');
    if (!msg) { b.hidden = true; return; }
    b.textContent = msg;
    b.className = 'banner' + (cls ? ' ' + cls : '');
    b.hidden = false;
  }
  function errText(status) {
    switch (status) {
      case 401: return 'Sign-in required';
      case 403: return 'Not allowed (read-only, or the phone denied it)';
      case 404: return 'Not found';
      case 408: return 'The phone did not answer in time';
      case 409: return 'Already exists';
      case 413: return 'Too large';
      case 429: return 'Too many attempts, wait a minute';
      case 499: return 'Cancelled on the phone';
      case 503: return 'Phone is busy, try again';
      default: return 'Something went wrong';
    }
  }
  function req(url, opts) {
    return fetch(url, opts).then(function (r) {
      if (!r.ok) { var e = new Error(errText(r.status)); e.status = r.status; throw e; }
      return r;
    });
  }
  function postJson(url, body) {
    return req(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  }

  // ---------------------------------------------------------------- theme / view
  function applyTheme(t) { if (t === 'light' || t === 'dark') document.documentElement.setAttribute('data-theme', t); }
  applyTheme(store('xt'));
  $('themeBtn').onclick = function () {
    var cur = document.documentElement.getAttribute('data-theme');
    if (!cur) cur = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark';
    var next = cur === 'light' ? 'dark' : 'light';
    applyTheme(next); store('xt', next);
  };
  st.view = store('xv') === 'list' ? 'list' : 'grid';
  st.sort = ['name', 'date', 'size'].indexOf(store('xs')) >= 0 ? store('xs') : 'name';
  $('sort').value = st.sort;
  function syncViewBtn() {
    var b = $('viewBtn');
    b.textContent = '';
    b.appendChild(ic(st.view === 'grid' ? 'list' : 'grid'));
    $('list').className = st.view;
  }
  $('viewBtn').onclick = function () { st.view = st.view === 'grid' ? 'list' : 'grid'; store('xv', st.view); syncViewBtn(); };
  $('sort').onchange = function () { st.sort = this.value; store('xs', st.sort); renderList(); };
  $('search').oninput = function () { st.q = this.value.trim().toLowerCase(); renderList(); };

  // ---------------------------------------------------------------- listing
  function visibleItems() {
    var arr = st.items.filter(function (it) { return !st.q || it.name.toLowerCase().indexOf(st.q) >= 0; });
    var s = st.sort;
    arr.sort(function (a, b) {
      if ((a.type === 'dir') !== (b.type === 'dir')) return a.type === 'dir' ? -1 : 1;
      if (s === 'date') return (b.modified || 0) - (a.modified || 0);
      if (s === 'size' && a.type !== 'dir') return (b.size || 0) - (a.size || 0);
      return a.name.toLowerCase() < b.name.toLowerCase() ? -1 : a.name.toLowerCase() > b.name.toLowerCase() ? 1 : 0;
    });
    return arr;
  }

  function renderCrumbs() {
    var nav = $('crumbs');
    nav.textContent = '';
    var parts = st.cwd ? st.cwd.split('/') : [], acc = '';
    function add(label, target, last) {
      if (last) { nav.appendChild(el('span', 'here', label)); return; }
      var a = el('a', null, label);
      a.tabIndex = 0;
      a.onclick = function () { go(target); };
      a.onkeydown = function (e) { if (e.key === 'Enter') go(target); };
      nav.appendChild(a);
    }
    add('Home', '', parts.length === 0);
    parts.forEach(function (p, i) {
      acc = join(acc, p);
      nav.appendChild(el('span', null, '/'));
      add(p, acc, i === parts.length - 1);
    });
  }
  function go(path) { location.hash = '#' + enc(path); }

  function updateButtons() {
    var n = st.selected.size;
    $('uploadBtn').hidden = st.readOnly;
    $('mkdirBtn').hidden = st.readOnly;
    $('renameBtn').hidden = st.readOnly;
    $('moveBtn').hidden = st.readOnly;
    $('delBtn').hidden = st.readOnly;
    $('zipBtn').disabled = n === 0;
    $('shareBtn').disabled = n !== 1;
    $('renameBtn').disabled = n !== 1;
    $('moveBtn').disabled = n === 0;
    $('delBtn').disabled = n === 0;
    $('selInfo').textContent = n ? n + ' selected' : '';
    var m = $('mode');
    m.textContent = st.readOnly ? 'Read-only' : 'Uploads allowed';
    m.className = 'chip' + (st.readOnly ? '' : ' rw');
  }

  function renderList() {
    var ul = $('list');
    ul.textContent = '';
    var items = visibleItems();
    if (!items.length) {
      ul.appendChild(el('li', 'empty', st.q ? 'No matches in this folder' : 'This folder is empty'));
    }
    st.viewerList = items.filter(playable);
    items.forEach(function (it) {
      var path = join(st.cwd, it.name), k = kindOf(it);
      var li = el('li', 'card ' + k + (st.selected.has(path) ? ' sel' : ''));

      var pick = el('label', 'pick');
      var cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.checked = st.selected.has(path);
      cb.setAttribute('aria-label', 'Select ' + it.name);
      cb.onchange = function () {
        if (cb.checked) st.selected.add(path); else st.selected.delete(path);
        li.classList.toggle('sel', cb.checked);
        updateButtons();
      };
      pick.appendChild(cb);

      var th = el('button', 'thumb');
      th.type = 'button';
      th.setAttribute('aria-label', (k === 'dir' ? 'Open folder ' : 'Open ') + it.name);
      th.appendChild(ic(iconName(k)));
      if (hasThumb(it)) {
        var img = document.createElement('img');
        img.alt = '';
        img.loading = 'lazy';
        img.decoding = 'async';
        img.onerror = function () { img.remove(); };
        img.src = '/api/thumb?path=' + enc(path);
        th.appendChild(img);
      }
      if (k !== 'dir' && ext(it.name)) th.appendChild(el('span', 'badge', ext(it.name).slice(0, 5).toUpperCase()));
      var open = function () { openItem(it, path); };
      th.onclick = open;

      var meta = el('div', 'meta');
      var nm = el('div', 'nm', it.name);
      nm.title = it.name;
      nm.onclick = open;
      meta.appendChild(nm);
      meta.appendChild(el('div', 'sub', k === 'dir' ? 'Folder' : fmtSize(it.size) + (it.modified ? ' \u00b7 ' + fmtDate(it.modified) : '')));

      li.appendChild(pick); li.appendChild(th); li.appendChild(meta);
      ul.appendChild(li);
    });
    updateButtons();
  }

  function openItem(it, path) {
    if (it.type === 'dir') { go(path); return; }
    if (playable(it)) {
      st.viewerIdx = st.viewerList.indexOf(it);
      if (st.viewerIdx >= 0) { showViewer(); return; }
    }
    download(path);
  }
  function download(path) { location.href = '/api/file?path=' + enc(path); }

  var waitTimer = 0;
  function refresh() {
    st.cwd = pathFromHash();
    st.selected = new Set();
    renderCrumbs();
    clearTimeout(waitTimer);
    // The first request from a new device waits for the owner to tap Allow on the phone.
    waitTimer = setTimeout(function () { banner('Waiting for the phone owner to allow this device\u2026', 'warn'); }, 1500);
    return req('/api/ping').then(function (r) { return r.json(); }).then(function (p) {
      st.readOnly = !!p.readOnly;
      return req('/api/list?path=' + enc(st.cwd));
    }).then(function (r) { return r.json(); }).then(function (d) {
      st.items = d.items;
      clearTimeout(waitTimer); banner('');
      renderList();
    }).catch(function (e) {
      clearTimeout(waitTimer);
      st.items = []; renderList();
      banner(e.message || 'Could not load', 'bad');
    });
  }

  // ---------------------------------------------------------------- toolbar actions
  function selectedPaths() { return Array.from(st.selected); }
  function nameOf(path) { return path.slice(path.lastIndexOf('/') + 1); }

  $('zipBtn').onclick = function () {
    var paths = selectedPaths();
    var url = '/api/zip?' + paths.map(function (p) { return 'path=' + enc(p); }).join('&');
    if (url.length > 6000) { toast('Too many items for one zip, select fewer'); return; }
    location.href = url;
  };

  $('delBtn').onclick = function () {
    var paths = selectedPaths();
    if (!paths.length || !window.confirm('Delete ' + paths.length + ' item(s) from the phone? This cannot be undone.')) return;
    var chain = Promise.resolve();
    paths.forEach(function (p) { chain = chain.then(function () { return postJson('/api/delete', { path: p }); }); });
    chain.then(function () { toast('Deleted'); return refresh(); })
      .catch(function (e) { toast(e.message); refresh(); });
  };

  // generic name prompt (a dialog, not window.prompt)
  function askName(title, value) {
    return new Promise(function (resolve) {
      var dlg = $('nameDlg'), input = $('nameInput');
      $('nameTitle').textContent = title;
      $('nameErr').hidden = true;
      input.value = value || '';
      var done = false;
      function finish(v) { if (done) return; done = true; dlg.removeEventListener('close', onClose); dlg.close(); resolve(v); }
      function onClose() { finish(null); }
      dlg.addEventListener('close', onClose);
      $('nameForm').onsubmit = function (e) {
        e.preventDefault();
        if (e.submitter && e.submitter.value === 'cancel') { finish(null); return; }
        var v = input.value.trim();
        if (!v || v.indexOf('/') >= 0 || v.indexOf('\\') >= 0 || v === '.' || v === '..') {
          $('nameErr').textContent = 'Enter a name without slashes';
          $('nameErr').hidden = false;
          return;
        }
        finish(v);
      };
      dlg.showModal();
      input.focus(); input.select();
    });
  }

  $('mkdirBtn').onclick = function () {
    askName('New folder', '').then(function (name) {
      if (!name) return;
      postJson('/api/mkdir', { path: join(st.cwd, name) }).then(refresh).catch(function (e) { toast(e.message); });
    });
  };
  $('renameBtn').onclick = function () {
    var p = selectedPaths()[0];
    if (!p) return;
    askName('Rename', nameOf(p)).then(function (name) {
      if (!name || name === nameOf(p)) return;
      postJson('/api/rename', { path: p, name: name }).then(refresh).catch(function (e) { toast(e.message); });
    });
  };

  // move: pick a destination folder
  var mv = { cwd: '', paths: [] };
  function loadMove() {
    $('movePath').textContent = 'Folder: /' + mv.cwd;
    $('moveErr').hidden = true;
    var ul = $('moveList');
    ul.textContent = '';
    function row(label, target, icn) {
      var li = el('li');
      li.appendChild(ic(icn || 'folder'));
      li.appendChild(el('span', null, label));
      li.onclick = function () { mv.cwd = target; loadMove(); };
      ul.appendChild(li);
    }
    if (mv.cwd) row('.. (up)', mv.cwd.indexOf('/') >= 0 ? mv.cwd.slice(0, mv.cwd.lastIndexOf('/')) : '', 'left');
    req('/api/list?path=' + enc(mv.cwd)).then(function (r) { return r.json(); }).then(function (d) {
      var dirs = d.items.filter(function (i) { return i.type === 'dir' && mv.paths.indexOf(join(mv.cwd, i.name)) < 0; });
      dirs.forEach(function (i) { row(i.name, join(mv.cwd, i.name)); });
      if (!dirs.length) ul.appendChild(el('li', 'muted', 'No subfolders'));
    }).catch(function (e) { $('moveErr').textContent = e.message; $('moveErr').hidden = false; });
  }
  $('moveBtn').onclick = function () {
    mv.paths = selectedPaths(); mv.cwd = st.cwd;
    loadMove();
    $('moveDlg').showModal();
  };
  $('moveHere').onclick = function () {
    var chain = Promise.resolve();
    mv.paths.forEach(function (p) { chain = chain.then(function () { return postJson('/api/move', { path: p, to: mv.cwd }); }); });
    chain.then(function () { $('moveDlg').close(); toast('Moved'); return refresh(); })
      .catch(function (e) { $('moveErr').textContent = e.message; $('moveErr').hidden = false; });
  };

  // share link
  $('shareBtn').onclick = function () {
    var p = selectedPaths()[0];
    if (!p) return;
    var dlg = $('shareDlg');
    $('shareWhat').textContent = nameOf(p);
    $('shareOut').hidden = true;
    $('shareMake').hidden = false;
    $('shareMake').disabled = false;
    $('shareMake').onclick = function () {
      this.disabled = true;
      var btn = this;
      postJson('/api/share', { path: p, ttl: parseInt($('shareTtl').value, 10) })
        .then(function (r) { return r.json(); })
        .then(function (d) {
          $('shareUrl').value = location.origin + d.url;
          $('shareOut').hidden = false;
          btn.hidden = true;
          $('shareUrl').focus(); $('shareUrl').select();
        })
        .catch(function (e) { toast(e.message); btn.disabled = false; });
    };
    dlg.showModal();
  };
  $('shareCopy').onclick = function () {
    var inp = $('shareUrl');
    function fallback() { inp.focus(); inp.select(); try { document.execCommand('copy'); toast('Link copied'); } catch (e) { toast('Press Ctrl+C to copy'); } }
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(inp.value).then(function () { toast('Link copied'); }, fallback);
    } else fallback();
  };

  // ---------------------------------------------------------------- viewer
  function showViewer() {
    var it = st.viewerList[st.viewerIdx];
    if (!it) return;
    var path = join(st.cwd, it.name), url = '/api/file?path=' + enc(path);
    var body = $('vbody');
    body.textContent = '';
    var k = kindOf(it), node;
    if (k === 'image') { node = document.createElement('img'); node.alt = it.name; node.src = url + '&inline=1'; }
    else if (k === 'video') { node = document.createElement('video'); node.controls = true; node.autoplay = true; node.playsInline = true; node.src = url + '&inline=1'; }
    else { node = document.createElement('audio'); node.controls = true; node.autoplay = true; node.src = url + '&inline=1'; }
    node.onerror = function () { body.textContent = ''; body.appendChild(el('p', 'na', 'This browser cannot play this file. Use Download.')); };
    body.appendChild(node);
    $('vname').textContent = it.name;
    $('vdl').href = url;
    $('vprev').hidden = $('vnext').hidden = st.viewerList.length < 2;
    var dlg = $('viewer');
    if (!dlg.open) dlg.showModal();
  }
  function stepViewer(d) {
    var n = st.viewerList.length;
    if (n < 2) return;
    st.viewerIdx = (st.viewerIdx + d + n) % n;
    showViewer();
  }
  function closeViewer() { $('viewer').close(); }
  $('vclose').onclick = closeViewer;
  $('vprev').onclick = function () { stepViewer(-1); };
  $('vnext').onclick = function () { stepViewer(1); };
  $('viewer').addEventListener('close', function () { $('vbody').textContent = ''; }); // stops playback
  document.addEventListener('keydown', function (e) {
    if ($('viewer').open) {
      if (e.key === 'ArrowLeft') stepViewer(-1);
      else if (e.key === 'ArrowRight') stepViewer(1);
      return;
    }
    var tag = (document.activeElement && document.activeElement.tagName) || '';
    if (e.key === '/' && tag !== 'INPUT' && tag !== 'SELECT') { e.preventDefault(); $('search').focus(); }
  });

  // ---------------------------------------------------------------- uploads
  var queue = [], running = false;

  function enqueue(files) {
    if (st.readOnly) { toast('The phone is read-only. Turn off read-only in XMD to upload.', 4500); return; }
    var dir = st.cwd;
    Array.prototype.forEach.call(files, function (f) {
      var row = el('li', 'qrow'), line = el('div', 'qline');
      var name = el('span', 'qname', f.name); name.title = f.name;
      var cancel = el('button', null); cancel.type = 'button'; cancel.setAttribute('aria-label', 'Cancel ' + f.name);
      cancel.appendChild(ic('x'));
      line.appendChild(name); line.appendChild(cancel);
      var bar = el('div', 'bar'), fill = document.createElement('i'); bar.appendChild(fill);
      var note = el('div', 'qnote', 'Waiting\u2026 \u00b7 ' + fmtSize(f.size));
      row.appendChild(line); row.appendChild(bar); row.appendChild(note);
      $('qlist').appendChild(row);
      var u = { file: f, dir: dir, row: row, fill: fill, note: note, cancel: cancel, state: 'queued', xhr: null };
      cancel.onclick = function () {
        if (u.state === 'queued') { u.state = 'cancelled'; row.remove(); syncQueue(); }
        else if (u.state === 'sending' && u.xhr) u.xhr.abort();
      };
      queue.push(u);
    });
    $('queue').hidden = false;
    pump();
  }
  function syncQueue() { $('queue').hidden = $('qlist').children.length === 0; }

  function pump() {
    if (running) return;
    var u = null;
    for (var i = 0; i < queue.length; i++) if (queue[i].state === 'queued') { u = queue[i]; break; }
    if (!u) {
      queue = queue.filter(function (q) { return q.state === 'sending'; });
      refresh();
      return;
    }
    running = true;
    send(u);
  }

  function send(u) {
    u.state = 'sending';
    var x = new XMLHttpRequest(), start = Date.now(), last = start, lastBytes = 0, speed = 0, gotProgress = false;
    u.xhr = x;
    var waitNote = setTimeout(function () {
      if (!gotProgress) u.note.textContent = 'Waiting for the phone to accept\u2026';
    }, 2500);
    function finish(ok, msg) {
      clearTimeout(waitNote);
      u.state = ok ? 'done' : 'failed';
      u.row.classList.add(ok ? 'done' : 'fail');
      if (ok) u.fill.style.width = '100%';
      u.note.textContent = msg;
      u.cancel.remove();
      running = false;
      pump();
    }
    x.open('POST', '/api/upload?path=' + enc(u.dir));
    x.upload.onprogress = function (e) {
      if (!e.lengthComputable) return;
      gotProgress = true;
      var now = Date.now(), dt = now - last;
      if (dt >= 400) {
        var inst = (e.loaded - lastBytes) * 1000 / dt;
        speed = speed ? 0.6 * speed + 0.4 * inst : inst;
        last = now; lastBytes = e.loaded;
      }
      var pct = Math.min(99, Math.round(100 * e.loaded / e.total));
      u.fill.style.width = pct + '%';
      u.note.textContent = pct + '% \u00b7 ' + fmtSize(e.loaded) + ' of ' + fmtSize(e.total) + (speed ? ' \u00b7 ' + fmtSpeed(speed) : '');
    };
    x.onload = function () { x.status < 300 ? finish(true, 'Saved on the phone \u00b7 ' + fmtSize(u.file.size)) : finish(false, errText(x.status)); };
    x.onerror = function () { finish(false, 'Connection lost'); };
    x.onabort = function () { finish(false, 'Cancelled'); };
    var f = new FormData();
    f.append('file', u.file, u.file.name);
    x.send(f);
  }

  $('qclear').onclick = function () {
    // Finished rows are tracked by the DOM only (pump() drops them from `queue`).
    Array.prototype.slice.call($('qlist').children).forEach(function (row) {
      if (row.classList.contains('done') || row.classList.contains('fail')) row.remove();
    });
    syncQueue();
  };
  $('uploadBtn').onclick = function () { $('file').click(); };
  $('file').onchange = function () { enqueue(this.files); this.value = ''; };

  // drag and drop anywhere on the page
  var dragDepth = 0;
  function hasFiles(e) { return e.dataTransfer && Array.prototype.indexOf.call(e.dataTransfer.types || [], 'Files') >= 0; }
  window.addEventListener('dragenter', function (e) { if (!hasFiles(e)) return; e.preventDefault(); dragDepth++; $('drop').hidden = false; });
  window.addEventListener('dragover', function (e) { if (hasFiles(e)) e.preventDefault(); });
  window.addEventListener('dragleave', function (e) { if (!hasFiles(e)) return; dragDepth = Math.max(0, dragDepth - 1); if (!dragDepth) $('drop').hidden = true; });
  window.addEventListener('drop', function (e) {
    if (!hasFiles(e)) return;
    e.preventDefault(); dragDepth = 0; $('drop').hidden = true;
    var files = Array.prototype.filter.call(e.dataTransfer.files, function (f) { return f.size > 0 || f.type; }); // skips folders
    if (files.length) enqueue(files);
  });

  // ---------------------------------------------------------------- start
  window.addEventListener('beforeunload', function (e) {
    if (running) { e.preventDefault(); e.returnValue = ''; }
  });
  window.addEventListener('hashchange', refresh);
  syncViewBtn();
  refresh();
})();
