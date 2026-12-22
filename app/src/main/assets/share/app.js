(function () {
  'use strict';
  var NS = 'http://www.w3.org/2000/svg';
  var $ = function (id) { return document.getElementById(id); };

  var st = {
    cwd: '', items: [], readOnly: true, selected: new Set(), selMode: false,
    view: 'list', sort: 'name', q: '', viewerList: [], viewerIdx: -1,
    tab: 'files', appsOn: false, apps: [], appsLoaded: false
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
  function fmtEta(sec) {
    sec = Math.max(0, Math.round(sec));
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;
    return (h ? h + ':' + (m < 10 ? '0' : '') + m : m) + ':' + (s < 10 ? '0' : '') + s;
  }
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
  function playable(it) { return hasThumb(it); }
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

  // ---------------------------------------------------------------- folder icons
  // The glyph is drawn over a filled folder, picked from the folder's name (icons.svg sprite).
  var GLYPH = {
    movies: 'movie', movie: 'movie', films: 'movie', videos: 'video_library', video: 'video_library',
    music: 'music_note', songs: 'music_note', audio: 'headphones', audiobooks: 'headphones', podcasts: 'podcasts',
    download: 'download', downloads: 'download', pictures: 'image', images: 'image', photos: 'image',
    dcim: 'camera', camera: 'camera', screenshots: 'screenshot', screenshot: 'screenshot',
    'screen recordings': 'screen_record', screenrecorder: 'screen_record', recordings: 'mic', 'voice recorder': 'mic',
    wallpapers: 'wallpaper', wallpaper: 'wallpaper', documents: 'description', docs: 'description',
    apps: 'android', apks: 'android', apk: 'android', android: 'android', alarms: 'alarm', notifications: 'notifications',
    ringtones: 'phone_in_talk', subtitles: 'subtitles', shows: 'live_tv', tv: 'live_tv', 'tv shows': 'live_tv', series: 'live_tv',
    torrents: 'share', archives: 'compress', compressed: 'compress', gifs: 'gif_box', bluetooth: 'bluetooth',
    xmd: 'xmd', x: 'x', line: 'line', signal: 'signal', threads: 'threads'
  };
  var BRANDS = ['whatsapp', 'telegram', 'instagram', 'facebook', 'messenger', 'snapchat', 'tiktok', 'pinterest',
    'reddit', 'discord', 'spotify', 'youtube', 'viber', 'wechat', 'newpipe', 'vlc'];
  function glyphFor(name) {
    var n = name.toLowerCase().trim();
    if (GLYPH.hasOwnProperty(n)) return GLYPH[n];
    for (var i = 0; i < BRANDS.length; i++) if (n.indexOf(BRANDS[i]) >= 0) return BRANDS[i];
    return null;
  }
  function svgEl(tag, attrs) {
    var e = document.createElementNS(NS, tag);
    for (var k in attrs) e.setAttribute(k, attrs[k]);
    return e;
  }
  function folderIcon(name) {
    var s = svgEl('svg', { 'class': 'fold', viewBox: '0 0 64 56', 'aria-hidden': 'true', focusable: 'false' });
    s.appendChild(svgEl('path', { 'class': 'back', d: 'M4 8a5 5 0 0 1 5-5h14.5a5 5 0 0 1 3.6 1.5L31 8h24a5 5 0 0 1 5 5v36a5 5 0 0 1-5 5H9a5 5 0 0 1-5-5z' }));
    s.appendChild(svgEl('path', { 'class': 'front', d: 'M4 19a5 5 0 0 1 5-5h46a5 5 0 0 1 5 5v30a5 5 0 0 1-5 5H9a5 5 0 0 1-5-5z' }));
    var g = glyphFor(name);
    if (g) s.appendChild(svgEl('use', { 'class': 'glyph', href: '/_ui/icons.svg#f-' + g, x: '21', y: '22', width: '22', height: '22' }));
    return s;
  }

  // ---------------------------------------------------------------- theme / view / sort / menu
  function applyTheme(t) { if (t === 'light' || t === 'dark') document.documentElement.setAttribute('data-theme', t); syncTheme(); }
  function currentTheme() {
    var cur = document.documentElement.getAttribute('data-theme');
    if (cur) return cur;
    return window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark';
  }
  function syncTheme() {
    var light = currentTheme() === 'light';
    $('themeLbl').textContent = light ? 'Dark theme' : 'Light theme';
    $('themeIc').firstElementChild.setAttribute('href', light ? '#i-moon' : '#i-sun');
  }
  $('themeBtn').onclick = function () {
    var next = currentTheme() === 'light' ? 'dark' : 'light';
    applyTheme(next); store('xt', next);
  };
  applyTheme(store('xt'));

  st.view = store('xv') === 'grid' ? 'grid' : 'list'; // list unless the visitor picked grid before
  st.sort = ['name', 'date', 'size'].indexOf(store('xs')) >= 0 ? store('xs') : 'name';
  function syncMenu() {
    Array.prototype.forEach.call($('sortMenu').querySelectorAll('[data-sort]'), function (b) {
      b.setAttribute('aria-checked', b.getAttribute('data-sort') === st.sort ? 'true' : 'false');
    });
    var grid = st.view === 'grid';
    $('viewBtn').firstElementChild.firstElementChild.setAttribute('href', grid ? '#i-list' : '#i-grid');
    $('viewBtn').setAttribute('aria-label', grid ? 'Switch to list view' : 'Switch to grid view');
    $('viewBtn').title = grid ? 'List view' : 'Grid view';
    $('list').className = st.view;
  }
  function closeMenu() {
    $('menu').hidden = true; $('menuBtn').setAttribute('aria-expanded', 'false');
    $('sortMenu').hidden = true; $('sortBtn').setAttribute('aria-expanded', 'false');
  }
  $('menuBtn').onclick = function (e) {
    e.stopPropagation();
    var open = $('menu').hidden;
    closeMenu();
    $('menu').hidden = !open;
    this.setAttribute('aria-expanded', open ? 'true' : 'false');
  };
  $('sortBtn').onclick = function (e) {
    e.stopPropagation();
    var open = $('sortMenu').hidden;
    closeMenu();
    $('sortMenu').hidden = !open;
    this.setAttribute('aria-expanded', open ? 'true' : 'false');
  };
  $('menu').onclick = function () { closeMenu(); };
  $('sortMenu').onclick = function (e) {
    var b = e.target.closest('button');
    if (!b || !b.hasAttribute('data-sort')) return;
    st.sort = b.getAttribute('data-sort'); store('xs', st.sort); syncMenu(); renderList(); closeMenu();
  };
  $('viewBtn').onclick = function () {
    st.view = st.view === 'grid' ? 'list' : 'grid'; store('xv', st.view); syncMenu(); renderList();
  };
  document.addEventListener('click', function (e) { if (!e.target.closest('.menuwrap')) closeMenu(); });

  // search: an icon in the top bar that expands over the title row
  function openSearch() { $('top').classList.add('searching'); $('search').focus(); }
  function closeSearch() {
    $('top').classList.remove('searching');
    if (st.q) { $('search').value = ''; st.q = ''; renderList(); }
  }
  $('searchBtn').onclick = openSearch;
  $('searchClose').onclick = closeSearch;
  $('search').oninput = function () { st.q = this.value.trim().toLowerCase(); renderList(); };
  $('search').onkeydown = function (e) { if (e.key === 'Escape') { e.stopPropagation(); closeSearch(); } };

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
    nav.scrollLeft = nav.scrollWidth;
  }
  function go(path) { location.hash = '#' + enc(path); }

  // top-bar status dot, toolbar vs selection bar
  function updateChrome() {
    var n = st.selected.size;
    dotLabel = st.readOnly ? 'Read-only: uploads are off' : 'Uploads allowed';
    paintDot();
    var onApps = st.tab === 'apps';
    var canWrite = !onApps && !st.readOnly && !st.selMode;
    $('mkdirBtn').hidden = !canWrite;
    $('uploadBtn').hidden = !canWrite;
    $('pathbar').hidden = onApps;
    $('selbar').hidden = onApps || !st.selMode;
    $('crumbs').hidden = onApps;
    $('list').hidden = onApps;
    $('apps').hidden = !onApps;
    $('selCount').textContent = n ? n + ' selected' : 'Select items';
    $('selNone').disabled = n === 0;
    $('dlBtn').disabled = n === 0;
    $('renameBtn').hidden = st.readOnly;
    $('renameBtn').disabled = n !== 1;
    var vis = visibleItems().length;
    $('selAll').disabled = vis === 0;
    $('selInvert').disabled = vis === 0;
    $('zipBtn').disabled = n === 0;
    if (!st.selMode) closeSelMenu();
  }

  function setSelected(path, on, li, cb) {
    if (on) st.selected.add(path); else st.selected.delete(path);
    if (li) li.classList.toggle('sel', on);
    if (cb) cb.checked = on;
    updateChrome();
  }

  function renderList() {
    if (st.tab === 'apps') { renderApps(); return; }
    var ul = $('list');
    ul.className = st.view;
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
        st.selMode = true;
        setSelected(path, cb.checked, li, cb);
      };
      pick.appendChild(cb);

      var th = el('button', 'thumb');
      th.type = 'button';
      th.setAttribute('aria-label', (k === 'dir' ? 'Open folder ' : 'Open ') + it.name);
      if (k === 'dir') th.appendChild(folderIcon(it.name));
      else th.appendChild(ic(iconName(k)));
      if (hasThumb(it)) {
        var img = document.createElement('img');
        img.alt = '';
        img.loading = 'lazy';
        img.decoding = 'async';
        img.onerror = function () { img.remove(); };
        img.src = '/api/thumb?path=' + enc(path);
        th.appendChild(img);
      }
      if (k !== 'dir' && ext(it.name) && st.view === 'grid') th.appendChild(el('span', 'badge', ext(it.name).slice(0, 5).toUpperCase()));
      // While selecting, tapping a row toggles it instead of opening it.
      var act = function () {
        if (st.selMode) setSelected(path, !st.selected.has(path), li, cb);
        else openItem(it, path);
      };
      th.onclick = act;

      var meta = el('div', 'meta');
      var nm = el('div', 'nm', it.name);
      nm.title = it.name;
      meta.onclick = act;
      meta.appendChild(nm);
      meta.appendChild(el('div', 'sub', k === 'dir' ? 'Folder' : fmtSize(it.size) + (it.modified ? ' \u00b7 ' + fmtDate(it.modified) : '')));

      li.appendChild(pick); li.appendChild(th); li.appendChild(meta);
      ul.appendChild(li);
    });
    updateChrome();
  }

  function openItem(it, path) {
    if (it.type === 'dir') { go(path); return; }
    if (playable(it)) {
      st.viewerIdx = st.viewerList.indexOf(it);
      if (st.viewerIdx >= 0) { showViewer(); return; }
    }
    enqueueDown([{ path: path, it: it }]);
  }

  var waitTimer = 0;
  // keep = true reloads the same folder and keeps what is selected (after an upload or rename).
  function refresh(keep) {
    var path = pathFromHash();
    if (!keep || path !== st.cwd) { st.selected = new Set(); st.selMode = false; }
    st.cwd = path;
    renderCrumbs();
    clearTimeout(waitTimer);
    // The first request from a new device waits for the owner to tap Allow on the phone.
    waitTimer = setTimeout(function () { banner('Waiting for the phone owner to allow this device\u2026', 'warn'); }, 1500);
    return req('/api/ping').then(function (r) { return r.json(); }).then(function (p) {
      st.readOnly = !!p.readOnly;
      var appsWas = st.appsOn;
      st.appsOn = !!p.apps;
      st.storage = p.total > 0 ? { free: p.free || 0, total: p.total } : null;
      if (st.appsOn !== appsWas) st.appsLoaded = false;
      syncTabs();
      return req('/api/list?path=' + enc(st.cwd));
    }).then(function (r) { return r.json(); }).then(function (d) {
      st.items = d.items;
      var names = {};
      st.items.forEach(function (i) { names[join(st.cwd, i.name)] = 1; });
      st.selected.forEach(function (p) { if (!names[p]) st.selected.delete(p); });
      clearTimeout(waitTimer); banner('');
      renderList();
    }).catch(function (e) {
      clearTimeout(waitTimer);
      st.items = []; renderList();
      banner(e.message || 'Could not load', 'bad');
    });
  }

  // ---------------------------------------------------------------- apps (only when the phone turned on "Share my apps")
  // free space on the phone, shown at the right of the Files / Apps row
  function paintStorage() {
    var box = $('storage'), s = st.storage;
    box.hidden = !s;
    if (!s) return;
    var used = Math.max(0, Math.min(100, Math.round(100 * (s.total - s.free) / s.total)));
    $('stFree').textContent = fmtSize(s.free);
    $('stOf').textContent = 'of ' + fmtSize(s.total);
    $('stBar').style.width = used + '%';
    box.classList.toggle('low', s.free / s.total < 0.1);
    box.title = fmtSize(s.free) + ' free of ' + fmtSize(s.total);
  }
  function syncTabs() {
    if (!st.appsOn && st.tab === 'apps') { st.tab = 'files'; st.q = ''; $('search').value = ''; }
    $('tabs').hidden = !st.appsOn && !st.storage;
    $('tabFiles').hidden = !st.appsOn;
    $('tabApps').hidden = !st.appsOn;
    paintStorage();
    $('tabFiles').setAttribute('aria-selected', st.tab === 'files' ? 'true' : 'false');
    $('tabApps').setAttribute('aria-selected', st.tab === 'apps' ? 'true' : 'false');
    $('search').placeholder = st.tab === 'apps' ? 'Search apps' : 'Search this folder';
    $('search').setAttribute('aria-label', $('search').placeholder);
  }
  function setTab(t) {
    if (st.tab === t) return;
    st.tab = t; st.q = ''; $('search').value = '';
    syncTabs();
    if (t === 'apps' && !st.appsLoaded) loadApps(); else renderList();
  }
  $('tabFiles').onclick = function () { setTab('files'); };
  $('tabApps').onclick = function () { setTab('apps'); };

  function loadApps() {
    banner('');
    req('/api/apps').then(function (r) { return r.json(); }).then(function (d) {
      st.apps = d.items || []; st.appsLoaded = true;
      renderList();
    }).catch(function (e) {
      st.apps = []; st.appsLoaded = false;
      renderList();
      banner(e.message || 'Could not load apps', 'bad');
    });
  }

  function renderApps() {
    var ul = $('apps');
    ul.textContent = '';
    var q = st.q;
    var apps = st.apps.filter(function (a) { return !q || a.name.toLowerCase().indexOf(q) >= 0 || a.pkg.toLowerCase().indexOf(q) >= 0; });
    if (!apps.length) ul.appendChild(el('li', 'empty', q ? 'No matching apps' : st.appsLoaded ? 'No apps to share' : 'Loading apps\u2026'));
    apps.forEach(function (a) {
      var li = el('li', 'card app');
      var th = el('div', 'appicon');
      var img = document.createElement('img');
      img.alt = ''; img.loading = 'lazy'; img.decoding = 'async';
      img.onerror = function () { img.remove(); };
      img.src = '/api/app-icon?pkg=' + enc(a.pkg);
      th.appendChild(img);
      var meta = el('div', 'meta');
      var nm = el('div', 'nm', a.name);
      nm.title = a.name + ' (' + a.pkg + ')';
      var sub = (a.version ? 'v' + a.version + ' \u00b7 ' : '') + fmtSize(a.size) + (a.splits ? ' \u00b7 ' + (a.splits + 1) + ' APKs, zip' : '');
      meta.appendChild(nm); meta.appendChild(el('div', 'sub', sub));
      // A plain link: the browser's own download manager handles big files, resume and progress.
      var dl = el('a', 'btn dl');
      dl.href = '/api/app?pkg=' + enc(a.pkg);
      dl.setAttribute('download', '');
      dl.setAttribute('aria-label', 'Download ' + a.name);
      dl.appendChild(ic('download'));
      dl.appendChild(el('span', 'lbl', 'Download'));
      li.appendChild(th); li.appendChild(meta); li.appendChild(dl);
      ul.appendChild(li);
    });
    updateChrome();
  }

  // ---------------------------------------------------------------- selection bar
  function selectedPaths() { return Array.from(st.selected); }
  function nameOf(path) { return path.slice(path.lastIndexOf('/') + 1); }
  function exitSelection() { st.selected = new Set(); st.selMode = false; renderList(); }

  $('selClose').onclick = exitSelection;
  // "N selected" opens the selection menu (Select all / Deselect all / Invert).
  function closeSelMenu() { $('selMenu').hidden = true; $('selMenuBtn').setAttribute('aria-expanded', 'false'); }
  $('selMenuBtn').onclick = function (e) {
    e.stopPropagation();
    var open = $('selMenu').hidden;
    $('selMenu').hidden = !open;
    this.setAttribute('aria-expanded', open ? 'true' : 'false');
  };
  document.addEventListener('click', function (e) { if (!$('selMenu').hidden && !e.target.closest('.selwrap')) closeSelMenu(); });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && !$('selMenu').hidden) closeSelMenu(); });
  $('selNone').onclick = function () { closeSelMenu(); st.selected = new Set(); renderList(); };
  $('selAll').onclick = function () {
    closeSelMenu();
    visibleItems().forEach(function (it) { st.selected.add(join(st.cwd, it.name)); });
    renderList();
  };
  $('selInvert').onclick = function () {
    closeSelMenu();
    visibleItems().forEach(function (it) {
      var p = join(st.cwd, it.name);
      if (st.selected.has(p)) st.selected.delete(p); else st.selected.add(p);
    });
    renderList();
  };
  $('zipBtn').onclick = function () {
    var present = {};
    st.items.forEach(function (i) { present[join(st.cwd, i.name)] = 1; });
    var paths = selectedPaths().filter(function (p) { return present[p]; });
    if (!paths.length) return;
    enqueueZip(paths);
    exitSelection();
  };
  $('dlBtn').onclick = function () {
    var byPath = {};
    st.items.forEach(function (i) { byPath[join(st.cwd, i.name)] = i; });
    var list = selectedPaths().filter(function (p) { return byPath[p]; }).map(function (p) { return { path: p, it: byPath[p] }; });
    if (!list.length) return;
    enqueueDown(list);
    exitSelection();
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
      postJson('/api/mkdir', { path: join(st.cwd, name) }).then(function () { return refresh(true); }).catch(function (e) { toast(e.message); });
    });
  };
  $('renameBtn').onclick = function () {
    var p = selectedPaths()[0];
    if (!p) return;
    askName('Rename', nameOf(p)).then(function (name) {
      if (!name || name === nameOf(p)) return;
      postJson('/api/rename', { path: p, name: name }).then(function () {
        st.selected = new Set();
        return refresh(true);
      }).catch(function (e) { toast(e.message); });
    });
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
    if ($('nameDlg').open) return;
    if (e.key === 'Escape') {
      if (!$('menu').hidden) closeMenu();
      else if ($('top').classList.contains('searching')) closeSearch();
      else if (st.selMode) exitSelection();
      return;
    }
    var tag = (document.activeElement && document.activeElement.tagName) || '';
    if (e.key === '/' && tag !== 'INPUT' && tag !== 'SELECT') { e.preventDefault(); openSearch(); }
  });

  // ---------------------------------------------------------------- transfers (uploads and downloads)
  var xfers = [];                 // every row currently in the panel
  var running = { up: false, down: false };
  var STREAM_LIMIT = 150 * 1048576; // bigger files are handed straight to the browser's own download manager
  var seq = 0;

  // The transfers live in a dialog (Hide keeps them running). The dot after the page title
  // shows the status, turns into a progress ring while something runs, and reopens the dialog.
  var dotLabel = 'Uploads allowed';
  var dotInfo = null;
  var wasActive = false;
  function paintDot() {
    var m = $('mode'), info = dotInfo, label = dotLabel, cls = 'dot', txt = '', icon = 'lock';
    var done = 0, failed = 0;
    xfers.forEach(function (u) { if (u.state === 'done') done++; else if (u.state === 'failed') failed++; });
    if (info && info.busy) {
      txt = info.pct == null ? String(info.count) : info.pct + '%';
      cls += ' busy' + (info.pct == null ? ' ind' : '');
      m.style.setProperty('--p', (info.pct || 0) + '%');
      label = info.verb + ' ' + txt + ' \u00b7 tap for details';
      m.hidden = false;
    } else if (xfers.length) {
      cls += failed ? ' bad' : ' ok';
      icon = failed ? 'warn' : 'check';
      txt = failed ? failed + ' failed' : 'Done';
      label = txt + ' \u00b7 tap to see transfers';
      m.hidden = false;
    } else if (st.readOnly) {
      txt = 'Read-only';
      m.hidden = false;
    } else {
      m.hidden = true; // nothing to say: no badge
    }
    m.className = cls;
    $('modeUse').setAttribute('href', '#i-' + icon);
    $('modePct').textContent = txt;
    m.title = label;
    m.setAttribute('aria-label', label);
  }
  function openQueue() { var q = $('queue'); if (!q.open) q.showModal(); }
  function syncQueue() {
    var q = $('queue');
    if (!xfers.length && q.open) q.close();
    renderSummary();
  }
  function cancelAll() {
    xfers.filter(function (u) { return u.state === 'queued'; }).forEach(function (u) { u.state = 'cancelled'; u.row.remove(); });
    xfers = xfers.filter(function (u) { return u.state !== 'cancelled'; });
    // queued rows go first: aborting a running one starts the next queued one
    xfers.forEach(function (u) { if (u.state === 'sending' && u.cancelFn) u.cancelFn(); });
    syncQueue();
  }

  function makeRow(u) {
    var row = el('li', 'qrow'), line = el('div', 'qline');
    line.appendChild(ic(u.dir === 'up' ? 'upload' : 'download'));
    var name = el('span', 'qname', u.name); name.title = u.name;
    line.appendChild(name);
    var bar = el('div', 'bar'), fill = document.createElement('i'); bar.appendChild(fill);
    var note = el('div', 'qnote');
    row.appendChild(line); row.appendChild(bar); row.appendChild(note);
    u.row = row; u.line = line; u.fill = fill; u.note = note;
    $('qlist').appendChild(row);
    resetRow(u);
  }
  function resetRow(u) {
    u.state = 'queued'; u.loaded = 0; u.speed = 0;
    u.row.className = 'qrow';
    u.fill.style.width = '0';
    u.note.textContent = 'Waiting\u2026' + (u.total ? ' \u00b7 ' + fmtSize(u.total) : '');
    var old = u.line.querySelector('button'); if (old) old.remove();
    var cancel = el('button', null); cancel.type = 'button'; cancel.setAttribute('aria-label', 'Cancel ' + u.name);
    cancel.appendChild(ic('x'));
    cancel.onclick = function () {
      if (u.state === 'queued') {
        u.state = 'cancelled'; u.row.remove();
        xfers = xfers.filter(function (x) { return x !== u; });
        syncQueue();
      } else if (u.state === 'sending' && u.cancelFn) u.cancelFn();
    };
    u.line.appendChild(cancel);
    u.cancel = cancel;
  }

  // Progress for one row: percent bar, bytes, speed and time left.
  function track(u, loaded, total) {
    var now = Date.now();
    u.loaded = loaded;
    if (total) u.total = total;
    if (!u.t) { u.t = now; u.tb = 0; }
    var dt = now - u.t;
    if (dt >= 400) {
      var inst = (loaded - u.tb) * 1000 / dt;
      u.speed = u.speed ? 0.6 * u.speed + 0.4 * inst : inst;
      u.t = now; u.tb = loaded;
    }
    if (u.total) {
      var pct = Math.min(99, Math.round(100 * loaded / u.total));
      u.fill.style.width = pct + '%';
      var left = u.speed ? ' \u00b7 ' + fmtEta((u.total - loaded) / u.speed) + ' left' : '';
      u.note.textContent = pct + '% \u00b7 ' + fmtSize(loaded) + ' of ' + fmtSize(u.total) + (u.speed ? ' \u00b7 ' + fmtSpeed(u.speed) : '') + left;
    } else {
      u.note.textContent = fmtSize(loaded) + (u.speed ? ' \u00b7 ' + fmtSpeed(u.speed) : '');
    }
    renderSummary();
  }
  function finishRow(u, ok, msg) {
    u.state = ok ? 'done' : 'failed';
    u.row.classList.add(ok ? 'done' : 'fail');
    if (ok) { u.fill.style.width = '100%'; u.loaded = u.total; }
    u.note.textContent = msg;
    u.cancel.remove();
    u.cancelFn = null;
    if (!ok && u.state === 'failed') {
      var retry = el('button', null); retry.type = 'button'; retry.setAttribute('aria-label', 'Retry ' + u.name);
      retry.appendChild(ic('retry'));
      retry.onclick = function () { resetRow(u); pump(u.dir); renderSummary(); };
      u.line.appendChild(retry);
    }
    running[u.dir] = false;
    renderSummary();
    pump(u.dir);
  }

  // One summary line and bar for everything in the panel.
  function renderSummary() {
    var active = 0, total = 0, loaded = 0, speed = 0, done = 0, failed = 0, up = 0, down = 0;
    xfers.forEach(function (u) {
      if (u.state === 'done') done++;
      else if (u.state === 'failed') { failed++; return; }
      if (u.state === 'queued' || u.state === 'sending') { active++; if (u.dir === 'up') up++; else down++; }
      total += u.total || 0;
      loaded += Math.min(u.loaded || 0, u.total || 0);
      if (u.state === 'sending') speed += u.speed || 0;
    });
    var s = $('qsum');
    if (active) {
      var verb = up && down ? 'Transferring' : up ? 'Uploading' : 'Downloading';
      var n = active + done;
      var txt = verb + ' \u00b7 ' + (done + 1) + ' of ' + n;
      if (speed) txt += ' \u00b7 ' + fmtSpeed(speed);
      if (speed && total > loaded) txt += ' \u00b7 ' + fmtEta((total - loaded) / speed) + ' left';
      s.textContent = txt;
      $('qall').style.width = (total ? Math.min(99, Math.round(100 * loaded / total)) : 0) + '%';
    } else {
      s.textContent = failed ? done + ' done \u00b7 ' + failed + ' failed' : 'All done';
      $('qall').style.width = failed && !done ? '0' : '100%';
    }
    $('qtitle').textContent = 'Transfers';
    $('qcancel').hidden = !active;
    var pct = active && total ? Math.min(99, Math.round(100 * loaded / total)) : null;
    dotInfo = active ? { busy: true, pct: pct, count: active, verb: up && down ? 'Transferring' : up ? 'Uploading' : 'Downloading' } : null;
    paintDot();
    if (wasActive && !active && !$('queue').open) toast(failed ? 'Transfers finished \u00b7 ' + failed + ' failed' : 'Transfers finished', 3500);
    wasActive = active > 0;
  }

  function pump(dir) {
    if (running[dir]) return;
    var u = null;
    for (var i = 0; i < xfers.length; i++) if (xfers[i].dir === dir && xfers[i].state === 'queued') { u = xfers[i]; break; }
    if (!u) {
      if (dir === 'up') refresh(true);
      return;
    }
    running[dir] = true;
    u.t = 0;
    if (dir === 'up') sendUp(u); else sendDown(u);
  }

  // ---- uploads
  function enqueueUp(files) {
    if (st.readOnly) { toast('The phone is read-only. Turn off read-only in XMD to upload.', 4500); return; }
    var dir = st.cwd;
    Array.prototype.forEach.call(files, function (f) {
      var u = { id: ++seq, dir: 'up', name: f.name, total: f.size, file: f, path: dir };
      xfers.push(u); makeRow(u);
    });
    openQueue();
    syncQueue();
    pump('up');
  }

  function sendUp(u) {
    u.state = 'sending';
    var x = new XMLHttpRequest(), gotProgress = false;
    u.cancelFn = function () { x.abort(); };
    var waitNote = setTimeout(function () {
      if (!gotProgress) u.note.textContent = 'Waiting for the phone to accept\u2026';
    }, 2500);
    function end(ok, msg) { clearTimeout(waitNote); finishRow(u, ok, msg); }
    x.open('POST', '/api/upload?path=' + enc(u.path));
    x.upload.onprogress = function (e) {
      if (!e.lengthComputable) return;
      gotProgress = true;
      track(u, e.loaded, e.total);
    };
    x.onload = function () { x.status < 300 ? end(true, 'Saved on the phone \u00b7 ' + fmtSize(u.file.size)) : end(false, errText(x.status)); };
    x.onerror = function () { end(false, 'Connection lost'); };
    x.onabort = function () { end(false, 'Cancelled'); };
    var f = new FormData();
    f.append('file', u.file, u.file.name);
    x.send(f);
    renderSummary();
  }

  // ---- downloads: files one by one (folders come as a zip)
  // Everything selected in one zip (the phone builds it while it streams).
  function enqueueZip(paths) {
    if (!paths.length) return;
    if (paths.length > 500) { toast('Too many items for one zip. Select 500 or fewer.', 4500); return; }
    var u = { id: ++seq, dir: 'down', name: (paths.length === 1 ? nameOf(paths[0]) : 'xmd-transfer') + '.zip', total: 0, path: paths[0], paths: paths, isDir: true };
    xfers.push(u); makeRow(u);
    openQueue();
    syncQueue();
    pump('down');
  }

  function enqueueDown(list) {
    list.forEach(function (d) {
      var isDir = d.it.type === 'dir';
      var u = { id: ++seq, dir: 'down', name: isDir ? d.it.name + '.zip' : d.it.name, total: isDir ? 0 : (d.it.size || 0), path: d.path, isDir: isDir };
      xfers.push(u); makeRow(u);
    });
    openQueue();
    syncQueue();
    pump('down');
  }

  function saveBlob(blob, name) {
    var a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = name;
    a.hidden = true;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(function () { URL.revokeObjectURL(a.href); }, 60000);
  }
  function nativeDownload(u, url) {
    var a = document.createElement('a');
    a.href = url; a.download = '';
    a.hidden = true;
    document.body.appendChild(a);
    a.click();
    a.remove();
    // The browser's download manager takes over, so there is no byte count to follow here.
    setTimeout(function () { finishRow(u, true, u.isDir ? 'Zip sent to your browser\u2019s downloads' : 'Sent to your browser\u2019s downloads \u00b7 ' + fmtSize(u.total)); }, 700);
  }

  function sendDown(u) {
    u.state = 'sending';
    var url = u.paths
      ? '/api/zip?' + u.paths.map(function (p) { return 'path=' + enc(p); }).join('&')
      : (u.isDir ? '/api/zip?path=' : '/api/file?path=') + enc(u.path);
    if (u.isDir || u.total > STREAM_LIMIT || !window.fetch || !window.AbortController || !window.ReadableStream) {
      u.note.textContent = u.isDir ? 'Zipping on the phone\u2026' : 'Large file, handing it to your browser\u2026';
      u.cancelFn = null;
      nativeDownload(u, url);
      renderSummary();
      return;
    }
    var ctl = new AbortController(), chunks = [], loaded = 0, gotData = false;
    u.cancelFn = function () { ctl.abort(); };
    var waitNote = setTimeout(function () {
      if (!gotData) u.note.textContent = 'Waiting for the phone to accept\u2026';
    }, 2500);
    function end(ok, msg) { clearTimeout(waitNote); chunks = []; finishRow(u, ok, msg); }
    fetch(url, { signal: ctl.signal, credentials: 'same-origin' }).then(function (r) {
      if (!r.ok) { var e = new Error(errText(r.status)); e.http = true; throw e; }
      var len = parseInt(r.headers.get('Content-Length') || '0', 10);
      if (len) u.total = len;
      var type = r.headers.get('Content-Type') || 'application/octet-stream';
      if (!r.body || !r.body.getReader) {
        return r.blob().then(function (b) { gotData = true; saveBlob(b, u.name); });
      }
      var reader = r.body.getReader();
      function pull() {
        return reader.read().then(function (x) {
          if (x.done) return;
          gotData = true;
          chunks.push(x.value);
          loaded += x.value.length;
          track(u, loaded, u.total);
          return pull();
        });
      }
      return pull().then(function () { saveBlob(new Blob(chunks, { type: type }), u.name); });
    }).then(function () {
      end(true, 'Downloaded \u00b7 ' + fmtSize(u.total || loaded));
    }).catch(function (e) {
      if (e && e.name === 'AbortError') end(false, 'Cancelled');
      else end(false, e && e.http ? e.message : 'Connection lost');
    });
    renderSummary();
  }

  $('qclear').onclick = function () {
    xfers = xfers.filter(function (u) {
      var finished = u.state === 'done' || u.state === 'failed';
      if (finished) u.row.remove();
      return !finished;
    });
    syncQueue();
  };
  $('qhide').onclick = function () { $('queue').close(); };
  $('qcancel').onclick = cancelAll;
  $('queue').addEventListener('click', function (e) { if (e.target === this) this.close(); }); // backdrop tap hides too
  $('mode').onclick = function () { if (xfers.length) openQueue(); else toast(dotLabel); };
  $('uploadBtn').onclick = function () { $('file').click(); };
  $('file').onchange = function () { enqueueUp(this.files); this.value = ''; };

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
    if (files.length) enqueueUp(files);
  });

  // ---------------------------------------------------------------- start
  window.addEventListener('beforeunload', function (e) {
    if (running.up || running.down) { e.preventDefault(); e.returnValue = ''; }
  });
  window.addEventListener('hashchange', function () { refresh(false); });
  syncMenu();
  syncTheme();
  refresh(false);
})();
