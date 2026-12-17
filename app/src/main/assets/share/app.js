(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var cwd = '', items = [], readOnly = true, selected = {};

  function pathFromHash() {
    try { return decodeURIComponent(location.hash.slice(1)); } catch (e) { return ''; }
  }
  function q(s) { return encodeURIComponent(s); }
  function join(dir, name) { return dir ? dir + '/' + name : name; }
  function fmtSize(n) {
    if (n < 1024) return n + ' B';
    var u = ['KB', 'MB', 'GB', 'TB'], i = -1;
    do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
    return n.toFixed(n < 10 ? 1 : 0) + ' ' + u[i];
  }
  function setStatus(t) { $('status').textContent = t || ''; }
  function errText(r) {
    if (r.status === 401) return 'Sign-in required';
    if (r.status === 403) return 'Not allowed (server is read-only?)';
    if (r.status === 404) return 'Not found';
    if (r.status === 409) return 'Already exists';
    if (r.status === 429) return 'Too many attempts, wait a minute';
    return 'Something went wrong';
  }
  function req(url, opts) {
    return fetch(url, opts).then(function (r) {
      if (!r.ok) throw new Error(errText(r));
      return r;
    });
  }
  function postJson(url, body) {
    return req(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  }

  function renderCrumbs() {
    var nav = $('crumbs');
    nav.textContent = '';
    var parts = cwd ? cwd.split('/') : [], acc = '';
    function add(label, target) {
      var a = document.createElement('a');
      a.textContent = label;
      a.onclick = function () { location.hash = '#' + encodeURIComponent(target); };
      nav.appendChild(a);
    }
    add('Home', '');
    parts.forEach(function (p) {
      acc = join(acc, p);
      nav.appendChild(document.createTextNode(' / '));
      add(p, acc);
    });
  }

  function updateButtons() {
    var n = Object.keys(selected).length;
    $('zipBtn').disabled = n === 0;
    $('delBtn').disabled = n === 0;
    $('uploadLbl').hidden = readOnly;
    $('mkdirBtn').hidden = readOnly;
    $('delBtn').hidden = readOnly;
    $('mode').textContent = readOnly ? 'Read-only' : 'Uploads allowed';
  }

  function renderList() {
    var ul = $('list');
    ul.textContent = '';
    if (!items.length) {
      var li = document.createElement('li');
      li.className = 'empty';
      li.textContent = 'This folder is empty';
      ul.appendChild(li);
    }
    items.forEach(function (it) {
      var path = join(cwd, it.name), li = document.createElement('li');
      var cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.checked = !!selected[path];
      cb.onchange = function () { if (cb.checked) selected[path] = true; else delete selected[path]; updateButtons(); };
      var a = document.createElement('a');
      a.className = 'name';
      a.textContent = (it.type === 'dir' ? '\uD83D\uDCC1 ' : '') + it.name;
      if (it.type === 'dir') a.onclick = function () { location.hash = '#' + encodeURIComponent(path); };
      else a.href = '/api/file?path=' + q(path);
      var meta = document.createElement('span');
      meta.className = 'meta';
      meta.textContent = it.type === 'dir' ? '' : fmtSize(it.size);
      li.appendChild(cb); li.appendChild(a); li.appendChild(meta);
      ul.appendChild(li);
    });
    updateButtons();
  }

  function refresh() {
    cwd = pathFromHash();
    selected = {};
    renderCrumbs();
    setStatus('Loading\u2026');
    return req('/api/ping').then(function (r) { return r.json(); }).then(function (p) {
      readOnly = !!p.readOnly;
      return req('/api/list?path=' + q(cwd));
    }).then(function (r) { return r.json(); }).then(function (d) {
      items = d.items; setStatus(''); renderList();
    }).catch(function (e) { items = []; renderList(); setStatus(e.message); });
  }

  function uploadOne(file) {
    return new Promise(function (resolve, reject) {
      var x = new XMLHttpRequest();
      x.open('POST', '/api/upload?path=' + q(cwd));
      x.upload.onprogress = function (e) {
        if (e.lengthComputable) setStatus('Uploading ' + file.name + ' \u2014 ' + Math.round(100 * e.loaded / e.total) + '%');
      };
      x.onload = function () { x.status < 300 ? resolve() : reject(new Error(errText(x))); };
      x.onerror = function () { reject(new Error('Connection lost')); };
      var f = new FormData();
      f.append('file', file, file.name);
      x.send(f);
    });
  }

  $('file').onchange = function () {
    var files = Array.prototype.slice.call(this.files), input = this;
    var chain = Promise.resolve();
    files.forEach(function (f) { chain = chain.then(function () { return uploadOne(f); }); });
    chain.then(function () { setStatus('Uploaded ' + files.length + ' file(s)'); input.value = ''; return refresh(); })
         .catch(function (e) { setStatus(e.message); input.value = ''; });
  };

  $('zipBtn').onclick = function () {
    var paths = Object.keys(selected);
    var url = '/api/zip?' + paths.map(function (p) { return 'path=' + q(p); }).join('&');
    if (url.length > 6000) { setStatus('Too many items selected for one zip'); return; }
    location.href = url;
  };

  $('mkdirBtn').onclick = function () {
    var name = window.prompt('Folder name');
    if (!name) return;
    postJson('/api/mkdir', { path: join(cwd, name) }).then(refresh).catch(function (e) { setStatus(e.message); });
  };

  $('delBtn').onclick = function () {
    var paths = Object.keys(selected);
    if (!paths.length || !window.confirm('Delete ' + paths.length + ' item(s) from the phone?')) return;
    var chain = Promise.resolve();
    paths.forEach(function (p) { chain = chain.then(function () { return postJson('/api/delete', { path: p }); }); });
    chain.then(refresh).catch(function (e) { setStatus(e.message); refresh(); });
  };

  window.addEventListener('hashchange', refresh);
  refresh();
})();
