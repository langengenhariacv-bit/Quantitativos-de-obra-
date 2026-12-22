// Ponte usada no navegador (iPhone/computador): mesma interface do window.TV do app Android,
// falando o protocolo SSAP da LG direto por WebSocket. Não tem infravermelho.
(function () {
  if (window.TV) return;

  const store = {
    get(k) { try { return localStorage.getItem(k) || ''; } catch (e) { return ''; } },
    set(k, v) { try { localStorage.setItem(k, v); } catch (e) {} },
    del(k) { try { localStorage.removeItem(k); } catch (e) {} }
  };
  const POINTER_URI = 'ssap://com.webos.service.networkinput/getPointerInputSocket';

  let pairingTemplate = null;
  const pairingReady = fetch('pairing.json').then(r => r.json()).then(j => { pairingTemplate = j; });

  let ws = null, pointer = null, registered = false, registerSigned = true;
  let seq = 0, gen = 0, ip = '', pointerPending = false, pointerAskedAt = 0, pointerDenied = false, queued = [];

  const emit = (state, detail) => { if (window.tvState) window.tvState(state, detail || ''); };

  function send(type, id, uri, payload) {
    if (!ws || ws.readyState !== 1) return;
    const m = { type, id };
    if (uri) m.uri = uri;
    if (payload) m.payload = payload;
    ws.send(JSON.stringify(m));
  }

  function register(signed) {
    const p = JSON.parse(JSON.stringify(pairingTemplate));
    if (!signed) {
      // TVs com firmware recente recusam o manifesto assinado antigo.
      delete p.manifest.signed;
      p.manifest.appVersion = '1.0';
      p.manifest.permissions.push('CONTROL_INPUT_TEXT', 'CONTROL_MOUSE_AND_KEYBOARD');
    }
    const key = store.get('lg_key');
    if (key) p['client-key'] = key;
    registerSigned = signed;
    if (!signed) store.set('lg_unsigned', '1');
    send('register', 'reg_' + (++seq), null, p);
  }

  function closeAll() {
    gen++;
    if (ws) ws.close();
    if (pointer) pointer.close();
    ws = pointer = null;
    registered = false;
    pointerPending = false;
    pointerDenied = false;
    queued = [];
  }

  // A partir do webOS 26 (firmware 43) a TV aceita o pareamento antigo, mas nega o canal das
  // setas (401). Refaz o pareamento com o manifesto sem assinatura; a TV pede para aceitar de novo.
  const denied = error => /401|insufficient permission/i.test(error || '');
  function repair() {
    store.del('lg_key');
    store.set('lg_unsigned', '1');
    emit('repair');
    connect(ip);
  }

  function connect(address) {
    closeAll();
    ip = address;
    store.set('lg_ip', ip);
    const g = gen;
    emit('connecting', ip);
    // Páginas https só podem abrir wss://; TVs antigas (antes de 2018) só têm ws:// na porta 3000.
    const urls = ['wss://' + ip + ':3001'];
    if (location.protocol !== 'https:') urls.push('ws://' + ip + ':3000');

    const attempt = i => {
      if (g !== gen) return;
      if (i >= urls.length) { ws = null; emit('offline', 'cert'); return; }
      let opened = false, s;
      try { s = new WebSocket(urls[i]); } catch (e) { attempt(i + 1); return; }
      ws = s;
      const timer = setTimeout(() => { if (!opened) s.close(); }, 4000);
      s.onopen = () => {
        if (g !== gen) { s.close(); return; }
        opened = true;
        clearTimeout(timer);
        pairingReady.then(() => { if (g === gen) register(!store.get('lg_unsigned')); });
      };
      s.onmessage = e => { if (g === gen) handle(e.data); };
      s.onclose = () => {
        clearTimeout(timer);
        if (g !== gen) return;
        if (!opened) { attempt(i + 1); return; }
        ws = pointer = null;
        registered = false;
        emit('offline', '');
      };
    };
    attempt(0);
  }

  function handle(text) {
    let d;
    try { d = JSON.parse(text); } catch (e) { return; }
    const id = d.id || '', payload = d.payload || {};
    if (id.startsWith('reg_')) {
      if (d.type === 'registered') {
        if (payload['client-key']) store.set('lg_key', payload['client-key']);
        registered = true;
        emit('connected', ip);
        askPointer();            // já deixa o canal das setas pronto
      } else if (d.type === 'response' && payload.pairingType === 'PROMPT') {
        emit('prompt');
      } else if (d.type === 'error') {
        if (registerSigned && /blacklisted/i.test(d.error || '')) register(false);
        else emit('refused', d.error);
      }
      return;
    }
    if (d.type === 'error' && registerSigned && denied(d.error)
        && (id.startsWith('ptr_') || /not registered/i.test(d.error))) { repair(); return; }
    if (id.startsWith('sub_')) {
      if (d.type !== 'error') emit('sub', JSON.stringify(payload));
      return;
    }
    if (id.startsWith('ptr_')) {
      if (payload.socketPath) openPointer(payload.socketPath);
      else {
        pointerPending = false; queued = [];
        if (denied(d.error)) { pointerDenied = true; return; }
      }
    }
    if (d.type === 'error') emit('error', d.error);
  }

  function openPointer(path) {
    // Em página https, troca o endereço ws:// que algumas TVs devolvem pela porta segura.
    if (location.protocol === 'https:' && path.startsWith('ws://')) {
      path = path.replace(/^ws:\/\/([^/:]+)(:\d+)?/, 'wss://$1:3001');
    }
    const g = gen;
    let s;
    try { s = new WebSocket(path); } catch (e) { pointerPending = false; queued = []; return; }
    s.onopen = () => {
      if (g !== gen) { s.close(); return; }
      pointer = s;
      pointerPending = false;
      queued.forEach(raw => s.send(raw));
      queued = [];
    };
    s.onclose = () => {
      if (pointer === s) pointer = null;
      if (g === gen) { pointerPending = false; queued = []; }
    };
  }

  function key(name) { return pointerSend('type:button\nname:' + name + '\n\n'); }

  // Canal do ponteiro: teclas, mover, clicar e rolar.
  function pointerSend(raw) {
    if (!registered || pointerDenied) return false;
    if (pointer && pointer.readyState === 1) { pointer.send(raw); return true; }
    if (queued.length < 64) queued.push(raw);
    askPointer();
    return true;
  }

  function askPointer() {
    // Se a TV não respondeu em 5 s, pede de novo em vez de travar as setas.
    if (pointerPending && Date.now() - pointerAskedAt < 5000) return;
    pointerPending = true;
    pointerAskedAt = Date.now();
    send('request', 'ptr_' + (++seq), POINTER_URI, null);
  }

  const askMotion = typeof DeviceMotionEvent !== 'undefined' && DeviceMotionEvent.requestPermission;
  // O Safari do iPhone informa a gravidade com o sinal trocado em relação aos outros navegadores.
  const gravitySign = askMotion ? -1 : 1;
  let awake = null, motionOn = false;
  function onMotion(e) {
    const r = e.rotationRate, g = e.accelerationIncludingGravity;
    if (!r || r.alpha === null || !g || !window.tvTurn) return;
    const dt = Math.min(e.interval > 1 ? e.interval / 1000 : e.interval || 0.016, 0.1), k = dt * Math.PI / 180;
    window.tvTurn(r.alpha * k, r.beta * k, r.gamma * k, g.x * gravitySign, g.y * gravitySign, g.z * gravitySign, dt);
  }
  async function gyro(on) {
    if (!on) {
      motionOn = false;
      window.removeEventListener('devicemotion', onMotion);
      if (awake) { awake.release().catch(() => {}); awake = null; }
      return true;
    }
    if (askMotion) {
      try { if (await DeviceMotionEvent.requestPermission() !== 'granted') return false; } catch (e) { return false; }
    }
    motionOn = true;
    window.addEventListener('devicemotion', onMotion);
    try {
      const lock = await navigator.wakeLock.request('screen');
      if (motionOn) awake = lock; else lock.release();
    } catch (e) {}
    return true;
  }

  window.TV = {
    hasIr: () => false,
    ir: () => false,
    connected: () => registered,
    connect,
    forget() { closeAll(); store.del('lg_ip'); store.del('lg_key'); store.del('lg_unsigned'); emit('offline', ''); },
    request(uri, payload) {
      if (!registered) return false;
      let p = null;
      if (payload) { try { p = JSON.parse(payload); } catch (e) { return false; } }
      send('request', 'req_' + (++seq), uri, p);
      return true;
    },
    key,
    pointer: pointerSend,
    subscribe(uri) { if (!registered) return false; send('subscribe', 'sub_' + (++seq), uri, null); return true; },
    query(uri) { if (!registered) return false; send('request', 'sub_' + (++seq), uri, null); return true; },
    getPref: n => store.get('ui_' + n),
    setPref: (n, v) => store.set('ui_' + n, v),
    savedIp: () => store.get('lg_ip'),
    // Varinha: o iPhone só libera o sensor depois de perguntar, em resposta a um toque.
    hasGyro: () => 'ontouchstart' in window && 'DeviceMotionEvent' in window && window.isSecureContext,
    gyro,
    vibrate() { if (navigator.vibrate) navigator.vibrate(12); }
  };

  window.addEventListener('load', () => {
    if (store.get('lg_ip')) connect(store.get('lg_ip'));
  });
  document.addEventListener('visibilitychange', () => {
    if (document.hidden && window.tvPaused) window.tvPaused();
    if (!document.hidden && !registered && (!ws || ws.readyState > 1) && store.get('lg_ip')) connect(store.get('lg_ip'));
  });
})();
