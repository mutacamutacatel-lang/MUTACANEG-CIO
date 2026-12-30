/* MUTACABIZ Stateless Relay Client
 * Vitrines remotas ficam apenas em RAM e expiram com a presença.
 * Mensagens/SMS/comentários são entregues à aplicação para persistência local.
 * Nunca grava vitrines, imagens ou snapshots no armazenamento do dispositivo.
 */
(function (w) {
  'use strict';
  if (w.MCBRelay) return;

  var LIMIT = 100 * 1024 * 1024;
  var TTL = 4500;
  var socket = null, active = false, reconnectTimer = 0, sweepTimer = 0;
  var cfg = null, remote = new Map(), listeners = Object.create(null);
  var retry = 1500, stopped = false, deviceId = '', heartbeatTimer = 0;

  function emit(name, detail) {
    try { w.dispatchEvent(new CustomEvent('mcb:relay:' + name, { detail: detail || {} })); } catch (_) {}
    (listeners[name] || []).slice().forEach(function (fn) { try { fn(detail || {}); } catch (_) {} });
  }
  function readCfg() {
    try {
      var raw = localStorage.getItem('mn');
      var root = raw ? JSON.parse(raw) : {};
      var c = root && root.cfg || {};
      var company = String(c.meshCompanyId || c.companyId || '').trim();
      var key = String(c.meshKey || '').trim();
      var url = String(c.relayUrl || c.mcbRelayUrl || '').trim();
      var role = String(root && root.user && (root.user.tipo || root.user.role) || 'DEVICE');
      return company && key && url ? { company: company, key: key, url: url, role: role } : null;
    } catch (_) { return null; }
  }
  function budgetKey() { return 'mcb_relay_budget_v1'; }
  function budgetState() {
    var day = new Date().toISOString().slice(0, 10);
    try {
      var b = JSON.parse(localStorage.getItem(budgetKey()) || 'null');
      if (b && b.day === day && Number.isFinite(+b.bytes)) return b;
    } catch (_) {}
    return { day: day, bytes: 0 };
  }
  function charge(bytes) {
    var b = budgetState();
    b.bytes += Math.max(0, bytes | 0);
    try { localStorage.setItem(budgetKey(), JSON.stringify(b)); } catch (_) {}
    if (b.bytes > LIMIT) {
      emit('budget', { used: b.bytes, limit: LIMIT, exceeded: true });
      disconnect(4008, 'limite diário local atingido');
      return false;
    }
    emit('budget', { used: b.bytes, limit: LIMIT, exceeded: false });
    return true;
  }
  function safePayload(value) {
    var raw;
    try { raw = JSON.stringify(value); } catch (_) { return false; }
    if (!raw || new TextEncoder().encode(raw).length > 12000) return false;
    if (/"(?:image|imagem|photo|foto|avatar|logo|base64|dataUrl|html|pageHtml)"\s*:/i.test(raw)) return false;
    if (/data:image\//i.test(raw)) return false;
    return true;
  }
  var dbPromise = null;
  function localDb() {
    if (!w.indexedDB) return Promise.reject(new Error('IndexedDB indisponível'));
    if (!dbPromise) dbPromise = new Promise(function (resolve, reject) {
      var req = indexedDB.open('MUTACABIZ_LOCAL_INTERACTIONS', 1);
      req.onupgradeneeded = function () {
        var db = req.result;
        if (!db.objectStoreNames.contains('interactions')) db.createObjectStore('interactions', { keyPath: 'id' });
      };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { reject(req.error || new Error('Falha IndexedDB')); };
    });
    return dbPromise;
  }
  function saveLocal(type, data, from, direction) {
    var record = {
      id: (w.crypto && crypto.randomUUID) ? crypto.randomUUID() : (Date.now() + '-' + Math.random().toString(36).slice(2)),
      type: type, data: data, from: String(from || ''), direction: direction || 'received',
      createdAt: Date.now()
    };
    return localDb().then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction('interactions', 'readwrite');
        tx.objectStore('interactions').put(record);
        tx.oncomplete = function () { resolve(record); };
        tx.onerror = function () { reject(tx.error || new Error('Falha ao guardar interação')); };
      });
    }).catch(function () {
      /* Fallback limitado; vitrines nunca passam por esta função. */
      try {
        var key = 'mcb_relay_interactions_v1', list = JSON.parse(localStorage.getItem(key) || '[]');
        list.push(record); if (list.length > 500) list = list.slice(-500);
        localStorage.setItem(key, JSON.stringify(list));
        return record;
      } catch (_) { return null; }
    });
  }
  function getLocalInteractions(limit) {
    limit = Math.max(1, Math.min(1000, Number(limit) || 200));
    return localDb().then(function (db) {
      return new Promise(function (resolve) {
        var tx = db.transaction('interactions', 'readonly'), req = tx.objectStore('interactions').getAll();
        req.onsuccess = function () { resolve((req.result || []).sort(function(a,b){return a.createdAt-b.createdAt;}).slice(-limit)); };
        req.onerror = function () { resolve([]); };
      });
    }).catch(function () {
      try { return JSON.parse(localStorage.getItem('mcb_relay_interactions_v1') || '[]').slice(-limit); }
      catch (_) { return []; }
    });
  }
  function hmacRoomToken(keyText) {
    if (!w.crypto || !crypto.subtle || !w.TextEncoder) return Promise.reject(new Error('WebCrypto indisponível'));
    var enc = new TextEncoder();
    return crypto.subtle.importKey('raw', enc.encode(keyText), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
      .then(function (key) { return crypto.subtle.sign('HMAC', key, enc.encode('MUTACABIZ-RELAY-v1')); })
      .then(function (buf) {
        return Array.prototype.map.call(new Uint8Array(buf), function (x) { return x.toString(16).padStart(2, '0'); }).join('');
      });
  }
  function forgetRemote(device) {
    if (device) remote.delete(String(device)); else remote.clear();
    emit('showcases', { items: Array.from(remote.values()), count: remote.size });
  }
  function send(frame) {
    if (!socket || socket.readyState !== 1 || !safePayload(frame)) return false;
    var wire = JSON.stringify(frame);
    var size = new TextEncoder().encode(wire).length;
    if (!charge(size)) return false;
    try { socket.send(wire); return true; } catch (_) { return false; }
  }
  function receive(frame) {
    if (!frame || typeof frame.type !== 'string') return;
    if (frame.type === 'hello:ok') {
      active = true; retry = 1500;
      emit('online', { device: deviceId, budgetBytesPerDay: frame.budgetBytesPerDay || LIMIT });
      send({ type: 'presence:request' });
      return;
    }
    if (frame.type === 'presence:online') {
      emit('peer-online', { device: frame.device });
      return;
    }
    if (frame.type === 'presence:offline') {
      forgetRemote(frame.device);
      emit('peer-offline', { device: frame.device });
      return;
    }
    if (frame.type === 'presence:request') {
      emit('presence-request', { device: frame.from });
      return;
    }
    if (frame.type === 'showcase:announce') {
      if (!frame.from || !frame.showcase || !safePayload(frame.showcase)) return;
      remote.set(String(frame.from), { device: String(frame.from), showcase: frame.showcase, seenAt: Date.now() });
      emit('showcases', { items: Array.from(remote.values()), count: remote.size });
      return;
    }
    if (frame.type === 'showcase:heartbeat') { var seen=remote.get(String(frame.from)); if(seen){seen.seenAt=Date.now();emit('showcases',{items:Array.from(remote.values()),count:remote.size});} return; }
    if (frame.type === 'showcase:withdraw') {
      forgetRemote(frame.from); return;
    }
    if (frame.type === 'message:deliver' || frame.type === 'sms:deliver' ||
        frame.type === 'comment:deliver' || frame.type === 'like:deliver') {
      /* A aplicação grava estes dados localmente; o relay não os persiste. */
      saveLocal(frame.type, frame.data, frame.from, 'received').then(function(record){
        emit(frame.type, Object.assign({}, frame, { localRecord: record }));
      });
      return;
    }
    if (frame.type === 'pong') return;
    if (frame.type === 'error') emit('error', frame);
  }
  function disconnect(code, reason) {
    active = false;
    if (socket) {
      var s = socket; socket = null;
      try { s.close(code || 1000, reason || 'offline'); } catch (_) {}
    }
    forgetRemote();
    emit('offline', { reason: reason || 'desligado' });
  }
  function connect() {
    if (stopped || socket || !w.WebSocket || !w.navigator || w.navigator.onLine === false) return;
    cfg = readCfg();
    if (!cfg) return;
    deviceId = '';
    try { deviceId = w.AndroidQR && w.AndroidQR.getDeviceId ? String(w.AndroidQR.getDeviceId()) : ''; } catch (_) {}
    if (!deviceId) deviceId = String((w.crypto && crypto.randomUUID) ? crypto.randomUUID() : ('web-' + Date.now() + '-' + Math.random().toString(36).slice(2)));
    hmacRoomToken(cfg.key).then(function (token) {
      if (stopped || socket || !cfg) return;
      var url = cfg.url.replace(/^http:/i, 'ws:').replace(/^https:/i, 'wss:').replace(/\/$/, '') + '/v1/relay';
      var ws;
      try { ws = new WebSocket(url); } catch (e) { schedule(); return; }
      socket = ws;
      ws.onopen = function () {
        var hello = JSON.stringify({ type: 'hello', company: cfg.company, device: deviceId, roomToken: token });
        if (charge(new TextEncoder().encode(hello).length)) ws.send(hello);
      };
      ws.onmessage = function (event) {
        var raw = String(event.data || '');
        if (!charge(new TextEncoder().encode(raw).length)) return;
        try { receive(JSON.parse(raw)); } catch (_) {}
      };
      ws.onerror = function () { emit('error', { code: 'RELAY_CONNECTION_ERROR' }); };
      ws.onclose = function () {
        if (socket === ws) socket = null;
        active = false; forgetRemote(); emit('offline', { reason: 'ligação encerrada' });
        schedule();
      };
    }).catch(function () { emit('error', { code: 'CRYPTO_UNAVAILABLE' }); schedule(); });
  }
  function schedule() {
    if (stopped || reconnectTimer) return;
    reconnectTimer = setTimeout(function () {
      reconnectTimer = 0; retry = Math.min(30000, retry * 1.7); connect();
    }, retry);
  }
  function sweep() {
    var now = Date.now(), changed = false;
    remote.forEach(function (v, id) { if (now - v.seenAt > TTL) { remote.delete(id); changed = true; } });
    if (changed) emit('showcases', { items: Array.from(remote.values()), count: remote.size });
  }
  function start() {
    stopped = false; connect();
    if (!sweepTimer) sweepTimer = setInterval(sweep, 1000);
    if (!heartbeatTimer) heartbeatTimer = setInterval(function(){ if(active)send({type:'showcase:heartbeat'}); }, 2000);
  }
  function stop() {
    stopped = true;
    if (reconnectTimer) clearTimeout(reconnectTimer);
    reconnectTimer = 0;
    if (sweepTimer) clearInterval(sweepTimer);
    if (heartbeatTimer) clearInterval(heartbeatTimer);
    sweepTimer = 0; heartbeatTimer = 0;
    disconnect(1000, 'parado pelo utilizador');
  }
  function on(name, fn) {
    if (typeof fn !== 'function') return function () {};
    (listeners[name] || (listeners[name] = [])).push(fn);
    return function () { listeners[name] = (listeners[name] || []).filter(function (x) { return x !== fn; }); };
  }
  var api = {
    start: start, stop: stop, on: on,
    isOnline: function () { return active; },
    getRemoteShowcases: function () { sweep(); return Array.from(remote.values()); },
    publishShowcase: function (showcase) { return send({ type: 'showcase:announce', showcase: showcase }); },
    withdrawShowcase: function () { return send({ type: 'showcase:withdraw' }); },
    sendMessage: function (data) { saveLocal('message:deliver', data, '', 'sent'); return send({ type: 'message:deliver', data: data }); },
    sendSms: function (data) { saveLocal('sms:deliver', data, '', 'sent'); return send({ type: 'sms:deliver', data: data }); },
    sendComment: function (data) { saveLocal('comment:deliver', data, '', 'sent'); return send({ type: 'comment:deliver', data: data }); },
    sendLike: function (data) { saveLocal('like:deliver', data, '', 'sent'); return send({ type: 'like:deliver', data: data }); },
    getStoredInteractions: getLocalInteractions,
    getTraffic: function () { return budgetState(); }
  };
  w.MCBRelay = api;
  w.addEventListener('online', connect);
  w.addEventListener('offline', function () { disconnect(1001, 'sem internet'); });
  w.addEventListener('storage', function (e) { if (e && e.key === 'mn') { disconnect(1000, 'configuração alterada'); connect(); } });
  /* A configuração pode ser carregada depois do HTML inicial. */
  var boot = setInterval(function () { if (readCfg()) { clearInterval(boot); start(); } }, 2500);
  setTimeout(function () { clearInterval(boot); }, 120000);
})(window);
