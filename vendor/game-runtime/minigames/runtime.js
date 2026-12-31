'use strict';
(function (G) {
  const launch = G.__igLaunch;
  const port = G.impoGameHost;
  for (const name of ['__igLaunch', 'impoGameHost'])
    try {
      delete G[name];
    } catch {}
  const performance = G.performance;
  const nativeFetch = G.fetch?.bind(G);
  const parseJSON = JSON.parse;
  const jsonPath = /^(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*\.json$/;
  const nativeTimeout = G.setTimeout.bind(G);
  const nativeClearTimeout = G.clearTimeout.bind(G);
  const assetReads = new Set();
  const assetTypes = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', webp: 'image/webp', wav: 'audio/wav', mp3: 'audio/mpeg', bin: 'application/octet-stream' };
  const packAssets = new Map();
  const assetRuntime = Number.isInteger(launch.packRuntime) && launch.packRuntime >= 4 && launch.packRuntime <= 7 &&
    launch.options?.extConfig?.sdkVersion === [null, null, '1.1', '1.2', '1.3', '1.4', '1.5', '2.0'][launch.packRuntime] && launch.packAssets;
  const godot = launch.packRuntime === 10 && launch.options?.extConfig?.sdkVersion === '2.3' && !!launch.packAssets;
  if (assetRuntime || godot) {
    const entries = Object.entries(launch.packAssets);
    let total = 0;
    if (entries.length > 96) throw new Error('Invalid pack assets');
    for (const [path, asset] of entries) {
      if (!/^assets\/(?:[a-z0-9_-]+\/)*[a-z0-9_-]+\.(?:png|jpg|jpeg|webp|wav|mp3|bin)$/.test(path) ||
          !Number.isInteger(asset?.bytes) || asset.bytes < 1 || asset.bytes > 16 * 1024 * 1024 || asset.type !== assetTypes[path.split('.').pop()])
        throw new Error('Invalid pack assets');
      total += asset.bytes;
      packAssets.set(path, Object.freeze({ bytes: asset.bytes, type: asset.type }));
    }
    if (total > 48 * 1024 * 1024) throw new Error('Invalid pack assets');
  }
  // Host 2.4 marks a verified first-party camera game. `page`: this page opens the camera after the host agreed.
  // `host`: the host opens it and sends the pictures. The game itself never gets a stream, a track or a video.
  const cameraMode = assetRuntime && launch.packRuntime === 7 && (launch.camera === 'page' || launch.camera === 'host') ? launch.camera : null;
  const motion = !cameraMode && assetRuntime && launch.packRuntime === 7 &&
    (launch.faceMotion === 'tilt' || launch.faceMotion === 'jaw') ? launch.faceMotion : null;
  const tilt = !cameraMode && !motion && assetRuntime && launch.packRuntime === 7 && launch.tilt === true;
  // A verified first-party Godot toy reads the same calibrated tilt from `toymix`. Its `wx` stays as it was.
  const godotTilt = godot && launch.tilt === true;
  // Host 2.6 carries the tracking engine and its models. The pack only names what it follows.
  const trackingModels = { body: { 'vision-body': 4650216 }, hand: { 'vision-hand-detector': 1919420, 'vision-hand-landmark': 2023432 } };
  const tracking = assetRuntime && launch.packRuntime === 7 && !motion && !tilt && typeof launch.tracking === 'string' &&
    Object.hasOwn(trackingModels, launch.tracking) ? launch.tracking : null;
  const modelWaits = new Map();
  let trackingEngine = null;
  const nativeFrame = G.requestAnimationFrame.bind(G);
  const nativeCancelFrame = G.cancelAnimationFrame.bind(G);
  const wx = Object.create(null);
  let playerControls = [];
  let engineBytes = null;
  const calls = Object.create(null);
  const listeners = new Map(),
    callbacks = new Map(),
    timers = new Map(),
    nextFrame = new Map(),
    modules = new Map(),
    defined = new Map(),
    jsonSources = new Map(),
    points = new Map(),
    touchIds = new Map(),
    contexts = new Set();
  let seq = 1,
    clock = 0,
    serial = 0,
    closed = false,
    started = false,
    jsonSourcesReady = false,
    paused = false,
    warming = false,
    pauseWaiting = false,
    dispatchingError = false,
    fps = 60,
    epoch = performance.now(),
    pausedTotal = 0,
    pausedAt = 0,
    due = 0,
    frameRequest = 0,
    frames = 0,
    oscillators = 0,
    touchEvents = 0,
    hides = 0,
    shows = 0,
    sampleAt = 0,
    samples = 0,
    currentFPS = 0;
  let safe = { ...launch.insets };
  const device = { platform: 'android', brand: 'Android', model: 'Android', system: 'Android', ...launch.device };
  let storage = new Map(Object.entries(launch.storage || {}));
  // A camera game keeps scores and progress, not pictures.
  const storeLimit = cameraMode || motion ? 64 * 1024 : 10 * 1024 * 1024;

  function post(message) {
    if (!closed) port.postMessage(JSON.stringify(message));
  }
  const stringify = (v) => {
    try {
      return typeof v === 'string'
        ? v
        : v instanceof Error
          ? String(v) + '\n' + (v.stack || '')
          : (JSON.stringify(v) ?? String(v));
    } catch {
      return String(v);
    }
  };
  function report(e) {
    const message = typeof e === 'string' ? e : String(e) + (e && e.stack ? '\n' + e.stack : '');
    if (!dispatchingError && listeners.get('error')?.size) {
      dispatchingError = true;
      try {
        emit('error', message);
      } finally {
        dispatchingError = false;
      }
    } else post({ t: 'error', message: message.slice(0, 4000) });
  }
  function invoke(fn, ...args) {
    if (typeof fn === 'function') {
      try {
        return fn(...args);
      } catch (e) {
        report(e);
      }
    }
  }
  function defer(fn) {
    Promise.resolve().then(() => {
      if (!closed) invoke(fn);
    });
  }
  function listen(key, fn) {
    if (typeof fn !== 'function') throw new TypeError('A listener must be a function');
    if (!listeners.has(key)) listeners.set(key, new Set());
    listeners.get(key).add(fn);
  }
  function off(key, fn) {
    if (fn) listeners.get(key)?.delete(fn);
    else listeners.delete(key);
  }
  function emit(key, detail) {
    if (closed) return;
    if (key.startsWith('touch') && detail) {
      detail.type = key;
      detail.preventDefault = () => {
        detail.defaultPrevented = true;
      };
      detail.stopPropagation = () => {
        detail.cancelBubble = true;
      };
    }
    for (const listener of [...(listeners.get(key) || [])]) invoke(listener, detail);
  }
  function pair(obj, suffix, key) {
    obj['on' + suffix] = (fn) => listen(key, fn);
    obj['off' + suffix] = (fn) => off(key, fn);
  }
  function done(name, opts, value, error) {
    if (closed) return;
    const msg = error && String(error.message || error);
    const result = msg
      ? { errMsg: name + ':fail ' + msg, errno: error.errno || -1 }
      : { errMsg: name + ':ok', ...(value || {}) };
    invoke(opts?.[msg ? 'fail' : 'success'], result);
    invoke(opts?.complete, result);
    return result;
  }
  function asyncCall(name, opts, task) {
    defer(() => {
      try {
        done(name, opts, task());
      } catch (e) {
        done(name, opts, null, e);
      }
    });
  }
  function service(name, opts = {}, params) {
    const key = seq++;
    calls[name] = (calls[name] || 0) + 1;
    callbacks.set(key, (v, e) => done(name, opts, v, e));
    let body;
    try {
      body = JSON.parse(JSON.stringify(params ?? opts ?? {}));
    } catch (e) {
      callbacks.delete(key);
      defer(() => done(name, opts, null, e));
      return;
    }
    post({ t: 'service', name, params: body, key });
  }
  function deliver(key, value, error) {
    const fn = callbacks.get(key);
    callbacks.delete(key);
    if (fn) invoke(fn, value, error ? new Error(error) : null);
  }
  const unavailable = () => {
    throw new Error('Unavailable for catalog games');
  };

  function info() {
    const w = Math.max(0, G.innerWidth),
      h = Math.max(0, G.innerHeight),
      ratio = G.devicePixelRatio || 1;
    const left = Math.min(w, safe.left),
      top = Math.min(h, safe.top),
      right = Math.max(left, w - safe.right),
      bottom = Math.max(top, h - safe.bottom);
    return {
      platform: device.platform,
      brand: device.brand,
      model: device.model,
      system: device.system,
      language: launch.language,
      pixelRatio: ratio,
      devicePixelRatio: ratio,
      windowWidth: w,
      windowHeight: h,
      screenWidth: w,
      screenHeight: h,
      screenTop: 0,
      statusBarHeight: top,
      safeArea: { left, top, right, bottom, width: right - left, height: bottom - top },
      deviceOrientation: w > h ? 'landscape' : 'portrait',
      fontSizeSetting: 16,
      benchmarkLevel: -1,
      enableDebug: false,
      SDKVersion: '0.1.0',
      version: launch.version,
      theme: G.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light',
    };
  }

  function step(now) {
    clock = now - epoch - pausedTotal;
    frames++;
    samples++;
    if (now - sampleAt >= 1000) {
      currentFPS = Math.round((samples * 1000) / (now - sampleAt || 1));
      sampleAt = now;
      samples = 0;
    }
    if (camera) drawCamera(camera, now);
    const pending = [...nextFrame.keys()];
    for (const [key, t] of [...timers]) {
      if (t.due > clock || !timers.has(key)) continue;
      if (t.period) t.due += t.period * Math.max(1, Math.floor((clock - t.due) / t.period) + 1);
      else timers.delete(key);
      invoke(t.fn, ...t.args);
      if (closed || paused) return;
    }
    for (const key of pending) {
      const fn = nextFrame.get(key);
      nextFrame.delete(key);
      if (fn) invoke(fn, clock);
      if (closed || paused) return;
    }
  }
  function loop(now) {
    frameRequest = 0;
    if (closed || paused || !started) return;
    frameRequest = nativeFrame(loop);
    if (now < due - 2) return;
    due = Math.max(due + 1000 / fps, now);
    step(now);
  }
  function schedule() {
    if (!frameRequest && started && !paused && !closed) frameRequest = nativeFrame(loop);
  }
  function timer(fn, ms, period, args) {
    if (typeof fn !== 'function') throw new TypeError('A timer requires a callback');
    const key = seq++,
      delay = Math.max(0, Number(ms) || 0);
    timers.set(key, { fn, due: clock + delay, period: period ? Math.max(1, delay) : 0, args });
    return key;
  }

  function pause() {
    if (warming) pauseWaiting = true;
    if (closed || paused || !started || warming) return;
    paused = true;
    cancelSpeech();
    closeCamera(camera, 'hide');
    closeMotion('hide');
    closeTilt('hide');
    endEditing();
    pausedAt = performance.now();
    if (frameRequest) nativeCancelFrame(frameRequest);
    frameRequest = 0;
    if (points.size) {
      const cancelled = [...points.values()];
      points.clear();
      touchIds.clear();
      emit('touchcancel', { touches: [], changedTouches: cancelled, timeStamp: pausedAt - epoch });
    }
    for (const context of contexts) context.suspend?.().catch(() => {});
    if (godot) screen.dispatchEvent(new Event('blur'));
    hides++;
    emit('hide', {});
  }
  function resume() {
    pauseWaiting = false;
    if (closed || !started || !paused) return;
    pausedTotal += performance.now() - pausedAt;
    paused = false;
    due = 0;
    sampleAt = performance.now();
    samples = 0;
    for (const context of contexts) context.resume?.().catch(() => {});
    shows++;
    if (godot) screen.dispatchEvent(new Event('focus'));
    emit('show', launch.options);
    schedule();
  }
  function resized() {
    if (!started || closed) return;
    const value = info();
    emit('resize', value);
    emit('deviceOrientationChange', { value: value.deviceOrientation });
  }

  function forward(kind, x, y, id) {
    let key = touchIds.get(id);
    if (key == null) {
      key = ++serial;
      touchIds.set(id, key);
    }
    const v = { identifier: key, pageX: x, pageY: y, clientX: x, clientY: y, x, y };
    if (kind === 'touchend' || kind === 'touchcancel') {
      points.delete(key);
      touchIds.delete(id);
    } else points.set(key, v);
    touchEvents++;
    emit(kind, { touches: [...points.values()], changedTouches: [v], timeStamp: performance.now() - epoch });
  }
  function wakeAudio() {
    for (const context of contexts) if (context.state === 'suspended') context.resume?.().catch(() => {});
  }
  for (const kind of ['touchstart', 'touchmove', 'touchend', 'touchcancel']) {
    G.addEventListener(
      kind,
      (event) => {
        if (editing && event.target === editing.field) return;
        if (event.cancelable) event.preventDefault();
        if (editing) {
          if (kind === 'touchstart') endEditing();
          return;
        }
        if (closed || paused || !started) return;
        if (kind === 'touchstart') wakeAudio();
        for (const t of event.changedTouches) {
          const id = 't' + t.identifier;
          if (kind === 'touchstart' || touchIds.has(id)) forward(kind, t.clientX, t.clientY, id);
        }
      },
      { passive: false, capture: true },
    );
  }
  const mouse = { pointerdown: 'touchstart', pointermove: 'touchmove', pointerup: 'touchend', pointercancel: 'touchcancel' };
  for (const [kind, name] of Object.entries(mouse)) {
    G.addEventListener(
      kind,
      (event) => {
        if (event.pointerType === 'touch' || closed || paused || !started) return;
        if (editing) {
          if (kind === 'pointerdown' && event.target !== editing.field) endEditing();
          return;
        }
        if (kind === 'pointermove' && !touchIds.has('p' + event.pointerId)) {
          emit('mousemove', { x: event.clientX, y: event.clientY, clientX: event.clientX, clientY: event.clientY });
          return;
        }
        if (kind === 'pointerdown') {
          if (event.button !== 0) return;
          wakeAudio();
          try { event.target?.setPointerCapture?.(event.pointerId); } catch {}
        }
        if (kind !== 'pointerdown' && !touchIds.has('p' + event.pointerId)) return;
        forward(name, event.clientX, event.clientY, 'p' + event.pointerId);
        emit(kind === 'pointerdown' ? 'mousedown' : kind === 'pointermove' ? 'mousemove' : 'mouseup', {
          x: event.clientX,
          y: event.clientY,
          button: 0,
        });
      },
      { capture: true },
    );
  }
  G.addEventListener('lostpointercapture', (event) => {
    const id = 'p' + event.pointerId;
    const point = points.get(touchIds.get(id));
    if (point && !closed && !paused) forward('touchcancel', point.clientX, point.clientY, id);
  });
  const cancelContacts = () => {
    if (!points.size || closed) return;
    const changedTouches = [...points.values()];
    points.clear();
    touchIds.clear();
    emit('touchcancel', { touches: [], changedTouches, timeStamp: performance.now() - epoch });
  };
  G.addEventListener('blur', cancelContacts);
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'hidden') cancelContacts(); });
  G.addEventListener('wheel', (event) => {
    if (!closed && !paused && started) emit('wheel', { deltaX: event.deltaX, deltaY: event.deltaY, deltaZ: event.deltaZ });
  });
  for (const kind of ['keydown', 'keyup']) {
    G.addEventListener(kind, (event) => {
      if (closed || paused || !started || editing || playerControls.includes(event.target) || event.target === retiredField || event.repeat) return;
      emit(kind, {
        key: event.key,
        code: event.keyCode,
        ctrlKey: event.ctrlKey,
        shiftKey: event.shiftKey,
        altKey: event.altKey,
        metaKey: event.metaKey,
      });
    });
  }
  G.addEventListener('contextmenu', (event) => { if (event.target !== editing?.field) event.preventDefault(); });
  G.addEventListener('resize', resized);
  G.addEventListener('error', (event) => {
    if (!closed) report(event.error || event.message || 'Script error');
  });
  G.addEventListener('unhandledrejection', (event) => {
    if (!closed && listeners.get('unhandledrejection')?.size)
      emit('unhandledrejection', { reason: stringify(event.reason), promise: event.promise });
  });
  G.matchMedia?.('(prefers-color-scheme: dark)').addEventListener?.('change', (event) => {
    if (started) emit('themeChange', { theme: event.matches ? 'dark' : 'light' });
  });
  port.onmessage = (event) => {
    let message;
    try {
      message = godot && event.data?.t === 'engine' && event.data.wasm instanceof ArrayBuffer ||
        tracking && event.data?.t === 'model' && event.data.bytes instanceof ArrayBuffer ||
        cameraMode === 'host' && event.data?.t === 'camera' && event.data.pixels instanceof ArrayBuffer ? event.data : JSON.parse(event.data);
    } catch {
      return;
    }
    if (message.t === 'engine') {
      engineBytes?.(message.wasm);
      engineBytes = null;
    } else if (message.t === 'model') modelWaits.get(message.name)?.(message.bytes);
    else if (message.t === 'reply') deliver(message.key, message.value, message.error);
    else if (message.t === 'pause') pause();
    else if (message.t === 'resume') resume();
    else if (tiltInput && message.key === tiltInput.key && message.t === 'tiltStop') closeTilt('ended');
    else if (tiltInput?.live && message.key === tiltInput.key && message.t === 'tilt' && !paused && !closed) {
      const { x, y } = message;
      if (Number.isFinite(x) && Number.isFinite(y) && Math.abs(x) <= 1 && Math.abs(y) <= 1) {
        tiltInput.at = performance.now();
        invoke(tiltInput.opts.change, { x, y, shake: message.shake === true });
      }
    }
    else if (motionRun && message.key === motionRun.key && message.t === 'motionStop') closeMotion('ended');
    else if (motionRun?.live && message.key === motionRun.key && message.t === 'motion' && !paused && !closed) {
      const value = message.value;
      if (value === null || Number.isFinite(value) && value >= (motion === 'jaw' ? 0 : -1) && value <= 1) {
        motionRun.sample = value === null ? -Infinity : performance.now();
        invoke(motionRun.opts.change, value);
      }
    }
    else if (message.t === 'camera' && message.pixels) cameraPicture(message);
    else if (message.t === 'cameraStop') {
      if (camera?.key === message.key) closeCamera(camera, 'ended', 'unavailable');
    } else if (message.t === 'insets') {
      safe = { ...message.insets };
      resized();
    } else if (message.t === 'memory') emit('memoryWarning', { level: 10 });
    else if (message.t === 'audio' && started) {
      interrupted = !!message.interrupted;
      if (interrupted) cancelSpeech();
      emit(interrupted ? 'audioInterruptionBegin' : 'audioInterruptionEnd', {});
    }
  };

  function normalize(path) {
    const parts = [];
    for (const part of path.split('/')) {
      if (!part || part === '.') continue;
      if (part === '..') {
        if (!parts.length) throw Error('Module outside package');
        parts.pop();
      } else parts.push(part);
    }
    return parts.join('/');
  }
  function resolve(path, parent) {
    if (typeof path !== 'string' || !path || path.includes(':') || path.includes('\\')) throw Error('Invalid module path');
    const dir = parent.slice(0, parent.lastIndexOf('/') + 1);
    const files =
      path[0] === '/'
        ? [path]
        : path.startsWith('.')
          ? [dir + path]
          : [path, dir + path, 'miniprogram_npm/' + path, 'node_modules/' + path];
    for (const base of files) {
      const p = normalize(base);
      for (const file of [p, p + '.js', p + '.json', p + '/index.js', p + '/index.json'])
        if (modules.has(file) || defined.has(file)) return file;
      const desc = defined.get(p + '/package.json');
      if (desc && desc.text != null) {
        const main = JSON.parse(desc.text).main;
        if (main) {
          const file = normalize(p + '/' + main);
          for (const n of [file, file + '.js', file + '/index.js']) if (defined.has(n)) return n;
        }
      }
    }
    throw Error('Cannot find module "' + path + '" from ' + (parent || '/'));
  }
  function requireFrom(parent) {
    function req(id) {
      const file = resolve(id, parent);
      if (modules.has(file)) return modules.get(file).exports;
      const mod = { id: file, filename: file, exports: {}, loaded: false };
      modules.set(file, mod);
      try {
        const item = defined.get(file);
        if (item.text != null) mod.exports = JSON.parse(item.text.replace(/^﻿/, ''));
        else item.fn.call(mod.exports, requireFrom(file), mod, mod.exports, file, file.split('/').slice(0, -1).join('/'));
        mod.loaded = true;
        return mod.exports;
      } catch (e) {
        modules.delete(file);
        throw e;
      }
    }
    req.resolve = (id) => resolve(id, parent);
    req.async = (id) => Promise.resolve().then(() => req(id));
    return req;
  }

  const pack = (v) =>
    JSON.stringify(v, (k, d) => (d instanceof ArrayBuffer ? { __igBuffer__: wx.arrayBufferToBase64(d) } : d));
  const unpack = (s) =>
    JSON.parse(s, (k, v) =>
      v && typeof v === 'object' && Object.keys(v).length === 1 && typeof v.__igBuffer__ === 'string'
        ? wx.base64ToArrayBuffer(v.__igBuffer__)
        : v,
    );
  const utf8 = (text) => new TextEncoder().encode(text).length;
  const entrySize = (k, v) => utf8(JSON.stringify(k)) + utf8(JSON.stringify(v)) + 2;
  const sizes = new Map();
  let storeTotal = 1;
  for (const [k, v] of storage) {
    sizes.set(k, entrySize(k, v));
    storeTotal += sizes.get(k);
  }
  const storeBytes = () => Math.max(2, storeTotal);
  function storeKey(key) {
    key = String(key);
    if (!key.length || key.length > 1024) throw new Error('invalid storage key');
    return key;
  }
  function storeSet(key, value) {
    key = storeKey(key);
    const text = pack(value);
    if (text === undefined) throw new Error('value is not serializable');
    if (utf8(text) > 1024 * 1024) throw new Error('storage item exceeds 1 MiB');
    const size = entrySize(key, text);
    if (storeTotal - (sizes.get(key) || 0) + size > storeLimit) throw new Error('storage quota exceeded');
    storeTotal += size - (sizes.get(key) || 0);
    sizes.set(key, size);
    storage.set(key, text);
    post({ t: 'store', op: 'set', key, value: text });
  }
  function storeRemove(key) {
    key = storeKey(key);
    if (!storage.delete(key)) return;
    storeTotal -= sizes.get(key) || 0;
    sizes.delete(key);
    post({ t: 'store', op: 'remove', key });
  }
  function storeClear() {
    storage.clear();
    sizes.clear();
    storeTotal = 1;
    post({ t: 'store', op: 'clear' });
  }

  const makeElement = Document.prototype.createElement;
  const nativeCanvas = (w, h) => {
    const cv = makeElement.call(document, 'canvas');
    cv.width = Math.max(1, Math.floor(w || 300));
    cv.height = Math.max(1, Math.floor(h || 150));
    cv.destroy = () => {};
    return cv;
  };
  let screen = null;
  function packURL(src) {
    if (assetRuntime || godot) {
      const asset = packAssets.get(src);
      if (!asset || !asset.type.startsWith('image/')) return 'about:blank';
      return launch.assets ? launch.assets[src] || 'about:blank' : launch.packOrigin + '/pack/' + src;
    }
    if (typeof src !== 'string') return src;
    if (/^(?:data:|blob:|https:\/\/)/i.test(src)) return src;
    if (/^[a-z][a-z0-9+.-]*:/i.test(src) || src.startsWith('//')) return 'about:blank';
    const path = normalize(src.replace(/^\.?\//, ''));
    if (launch.assets) return Object.hasOwn(launch.assets, path) ? launch.assets[path] : 'about:blank';
    return '/pack/' + path;
  }
  const imageSource = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, 'src');
  function gameImage() {
    const img = new Image();
    Object.defineProperty(img, 'src', {
      get: () => imageSource.get.call(img),
      set: (value) => imageSource.set.call(img, packURL(value)),
    });
    return img;
  }
  if (!G.CanvasRenderingContext2D.prototype.roundRect) {
    G.CanvasRenderingContext2D.prototype.roundRect = function (x, y, w, h, r = 0) {
      const radius = Math.min(Math.abs(Array.isArray(r) ? r[0] || 0 : r), Math.abs(w) / 2, Math.abs(h) / 2);
      this.moveTo(x + radius, y);
      this.arcTo(x + w, y, x + w, y + h, radius);
      this.arcTo(x + w, y + h, x, y + h, radius);
      this.arcTo(x, y + h, x, y, radius);
      this.arcTo(x, y, x + w, y, radius);
      this.closePath();
    };
  }

  G.GameGlobal = G;
  G.global = G;
  G.requestAnimationFrame = (fn) => {
    const id = seq++;
    nextFrame.set(id, fn);
    return id;
  };
  G.cancelAnimationFrame = (id) => nextFrame.delete(id);
  G.setTimeout = (fn, ms, ...args) => timer(fn, ms, false, args);
  G.setInterval = (fn, ms, ...args) => timer(fn, ms, true, args);
  G.clearInterval = G.clearTimeout = (id) => timers.delete(id);
  for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'WebTransport', 'EventSource', 'Worker', 'SharedWorker'])
    try {
      delete G[name];
    } catch {}
  try {
    Object.defineProperty(Document.prototype, 'cookie', { get: () => '', set: () => {}, configurable: false });
  } catch {}
  for (const name of ['XSLTProcessor', 'DOMParser'])
    try {
      delete G[name];
    } catch {}
  let openMedia = null;
  // Taken before a camera page loses it: only `llm` below may turn a canvas into a picture there.
  const canvasURL = HTMLCanvasElement.prototype.toDataURL;
  if (cameraMode || motion) {
    const devices = port.mediaDevices || G.navigator.mediaDevices;
    if (cameraMode === 'page' && devices?.getUserMedia) openMedia = devices.getUserMedia.bind(devices);
    const hide = (owner, names) => {
      for (const name of names)
        try {
          if (owner && name in owner) Object.defineProperty(owner, name, { value: undefined, writable: false, configurable: false });
        } catch {}
    };
    hide(Navigator.prototype, ['mediaDevices', 'getUserMedia', 'webkitGetUserMedia', 'mozGetUserMedia']);
    hide(G, ['MediaRecorder', 'ImageCapture', 'MediaStreamTrackProcessor', 'VideoEncoder', 'localStorage', 'sessionStorage']);
    hide(HTMLCanvasElement.prototype, ['captureStream', 'toDataURL', 'toBlob']);
    hide(G.OffscreenCanvas?.prototype, ['convertToBlob']);
  }
  const elementAllowed = (tag) => (godot ? /^(canvas|img|div|link)$/i : /^(canvas|img)$/i).test(String(tag));
  for (const [proto, name, pick] of [
    [Document.prototype, 'createElement', (a) => a[0]],
    [Document.prototype, 'createElementNS', (a) => (a[0] === 'http://www.w3.org/1999/xhtml' ? a[1] : '')],
  ]) {
    const original = proto[name];
    Object.defineProperty(proto, name, {
      value: function (...args) {
        if (!elementAllowed(pick(args))) throw new DOMException('Element unavailable for catalog games', 'NotSupportedError');
        return original.apply(this, args);
      },
      writable: false,
      configurable: false,
    });
  }
  for (const name of ['createHTMLDocument', 'createDocument'])
    Object.defineProperty(DOMImplementation.prototype, name, { value: unavailable, writable: false, configurable: false });
  for (const name of ['serviceWorker', 'sendBeacon'])
    try {
      Object.defineProperty(Navigator.prototype, name, { get: () => undefined, configurable: false });
    } catch {}

  const initial = { query: {}, scene: 1001, path: 'game.js', ...launch.options };
  let enter = initial;
  listen('show', (o) => {
    enter = { ...enter, ...o };
  });
  const clone = (x) => JSON.parse(JSON.stringify(x));
  wx.getLaunchOptionsSync = () => clone(initial);
  wx.getEnterOptionsSync = () => clone(enter);
  wx.getExtConfigSync = () => clone(initial.extConfig || {});
  wx.getExtConfig = (opts = {}) => asyncCall('getExtConfig', opts, () => ({ extConfig: wx.getExtConfigSync() }));
  wx.getAccountInfoSync = () => ({
    miniProgram: { appId: initial.query.game || '', version: '', envVersion: initial.envVersion || 'release' },
  });
  for (const name of ['getAppBaseInfo', 'getDeviceInfo', 'getWindowInfo', 'getSystemInfoSync']) wx[name] = info;
  wx.getSystemInfo = wx.getSystemInfoAsync = (opts = {}) => asyncCall('getSystemInfo', opts, info);
  wx.getSystemSetting = () => ({ deviceOrientation: info().deviceOrientation });
  wx.getAppAuthorizeSetting = () => ({
    cameraAuthorized: 'not determined',
    microphoneAuthorized: 'not determined',
    locationAuthorized: 'not determined',
    albumAuthorized: 'not determined',
  });
  wx.getMenuButtonBoundingClientRect = () => {
    const { windowWidth: w, safeArea } = info();
    const top = safeArea.top + 6;
    return { left: w - 98, right: w - 10, width: 88, height: 32, top, bottom: top + 32 };
  };
  wx.setEnableDebug = (o = {}) =>
    asyncCall('setEnableDebug', o, () => {
      if (typeof o.enableDebug !== 'boolean') throw TypeError('enableDebug must be a boolean');
    });
  wx.getPerformance = () => G.performance;
  wx.requestAnimationFrame = G.requestAnimationFrame;
  wx.cancelAnimationFrame = G.cancelAnimationFrame;
  wx.setPreferredFramesPerSecond = (f) => {
    fps = Math.max(1, Math.min(120, Math.trunc(f) || 60));
  };
  wx.getRandomValues = (o = {}) =>
    asyncCall('getRandomValues', o, () => {
      const length = Math.trunc(o.length);
      if (!(length > 0 && length <= 65536)) throw RangeError('invalid length');
      return { randomValues: G.crypto.getRandomValues(new Uint8Array(length)).buffer };
    });
  wx.getUserCryptoManager = () => ({ getRandomValues: wx.getRandomValues });
  wx.createImageData = (w, h, data) =>
    typeof w === 'number' && data ? new G.ImageData(data, w, h) : new G.ImageData(w, h, data);
  wx.encode = ({ data, encoding = 'utf-8' }) => {
    if (!/^utf-?8$/i.test(encoding)) throw new Error('unsupported encoding');
    return new TextEncoder().encode(String(data)).buffer;
  };
  wx.decode = ({ data, encoding = 'utf-8' }) => {
    if (!/^utf-?8$/i.test(encoding)) throw new Error('unsupported encoding');
    return new TextDecoder().decode(data);
  };
  wx.arrayBufferToBase64 = (buffer) => {
    const bytes = new Uint8Array(buffer);
    let text = '';
    for (let i = 0; i < bytes.length; i += 32768) text += String.fromCharCode(...bytes.subarray(i, i + 32768));
    return G.btoa(text);
  };
  wx.base64ToArrayBuffer = (value) => {
    const text = G.atob(String(value));
    const bytes = new Uint8Array(text.length);
    for (let i = 0; i < text.length; i++) bytes[i] = text.charCodeAt(i);
    return bytes.buffer;
  };
  wx.env = Object.freeze({ USER_DATA_PATH: 'wxfile://usr' });
  for (const [name, key] of Object.entries({
    Wheel: 'wheel',
    MouseDown: 'mousedown',
    MouseUp: 'mouseup',
    MouseMove: 'mousemove',
    KeyDown: 'keydown',
    KeyUp: 'keyup',
    Message: 'message',
    TouchStart: 'touchstart',
    TouchMove: 'touchmove',
    TouchEnd: 'touchend',
    TouchCancel: 'touchcancel',
    Show: 'show',
    Hide: 'hide',
    WindowResize: 'resize',
    Error: 'error',
    UnhandledRejection: 'unhandledrejection',
    MemoryWarning: 'memoryWarning',
    AudioInterruptionBegin: 'audioInterruptionBegin',
    AudioInterruptionEnd: 'audioInterruptionEnd',
    KeyboardHeightChange: 'keyboardHeightChange',
    KeyboardInput: 'keyboardInput',
    KeyboardConfirm: 'keyboardConfirm',
    KeyboardComplete: 'keyboardComplete',
    DeviceOrientationChange: 'deviceOrientationChange',
    AccelerometerChange: 'accelerometerChange',
    GyroscopeChange: 'gyroscopeChange',
    DeviceMotionChange: 'deviceMotionChange',
    CompassChange: 'compassChange',
    ThemeChange: 'themeChange',
    UserCaptureScreen: 'userCaptureScreen',
    ShareAppMessage: 'shareAppMessage',
    ShareTimeline: 'shareTimeline',
    AddToFavorites: 'addToFavorites',
    CopyUrl: 'copyUrl',
    GamepadConnected: 'gamepadConnected',
    GamepadDisconnected: 'gamepadDisconnected',
  }))
    pair(wx, name, key);
  wx.exitMiniProgram = (opts = {}) => {
    closeCamera(camera, 'hide');
    closeMotion('hide');
    closeTilt('hide');
    done('exitMiniProgram', opts, {});
    post({ t: 'exit' });
  };
  wx.onEvent = (name, fn) => listen(String(name), fn);
  wx.offEvent = (name, fn) => off(String(name), fn);
  wx.invoke = (action, params, callback) => {
    if (action === 'finish') { closeTilt(); closeMotion(); }
    return service(
      'plugin:' + action,
      { success: (r) => invoke(callback, r), fail: (r) => invoke(callback, r) },
      params || {},
    );
  };
  wx.getLogManager = wx.getRealtimeLogManager = () => G.console;
  wx.loadSubpackage = wx.preDownloadSubpackage = (o = {}) => {
    asyncCall(o.packageType === 'workers' ? 'preDownloadSubpackage' : 'loadSubpackage', o, () => {
      throw Error('unknown subpackage');
    });
    return { onProgressUpdate() {}, offProgressUpdate() {} };
  };
  wx.getUpdateManager = () => ({
    onCheckForUpdate(f) {
      defer(() => invoke(f, { hasUpdate: false }));
    },
    onUpdateReady() {},
    onUpdateFailed() {},
    applyUpdate() {},
  });
  const pulses = [];
  let nextPulse = 0;
  function feedback(name, opts, type) {
    if (started && !closed && !paused) {
      const at = performance.now();
      while (pulses.length && at - pulses[0] >= 2000) pulses.shift();
      if (at >= nextPulse && pulses.length < 6) {
        nextPulse = at + (type === 'long' ? 600 : 100);
        pulses.push(at);
        try { post({ t: 'vibrate', type }); } catch { /* Host departed. */ }
      }
    }
    asyncCall(name, opts, () => {});
  }
  wx.vibrateShort = (o = {}) => feedback('vibrateShort', o, ['light', 'medium', 'heavy'].includes(o?.type) ? o.type : 'medium');
  wx.vibrateLong = (o = {}) => feedback('vibrateLong', o, 'long');
  wx.setStorageSync = (k, v) => storeSet(k, v);
  wx.getStorageSync = (k) => {
    const s = storage.get(storeKey(k));
    return s == null ? '' : unpack(s);
  };
  wx.removeStorageSync = (k) => storeRemove(k);
  wx.clearStorageSync = () => storeClear();
  wx.getStorageInfoSync = () => ({
    keys: [...storage.keys()],
    currentSize: Math.ceil(storeBytes() / 1024),
    limitSize: storeLimit / 1024,
  });
  wx.batchGetStorageSync = (keys) => keys.map(wx.getStorageSync);
  wx.batchSetStorageSync = (list) => {
    for (const { key, value } of list) wx.setStorageSync(key, value);
  };
  wx.setStorage = (o = {}) => asyncCall('setStorage', o, () => void storeSet(o.key, o.data));
  wx.getStorage = (o = {}) =>
    asyncCall('getStorage', o, () => {
      if (!storage.has(storeKey(o.key))) throw Error('data not found');
      return { data: wx.getStorageSync(o.key) };
    });
  wx.removeStorage = (o = {}) => asyncCall('removeStorage', o, () => void storeRemove(o.key));
  wx.clearStorage = (o = {}) => asyncCall('clearStorage', o, () => void storeClear());
  wx.getStorageInfo = (o = {}) => asyncCall('getStorageInfo', o, wx.getStorageInfoSync);
  let editing = null;
  let retiredField = null;
  function keyboardValue(field, value) {
    const text = String(value ?? '').replace(/[\r\n]/g, field.localName === 'textarea' ? '\n' : '');
    return text.slice(0, field.maxLength).replace(/[\uD800-\uDBFF]$/, '');
  }
  function endEditing() {
    const current = editing;
    if (!current) return;
    editing = null;
    const { field } = current;
    const value = keyboardValue(field, field.value);
    retiredField = field;
    field.value = '';
    field.remove();
    emit('keyboardComplete', { value });
    emit('keyboardHeightChange', { height: 0 });
    defer(() => { if (retiredField === field) retiredField = null; });
  }
  function keyboardHeight() {
    if (!editing) return;
    const viewport = G.visualViewport;
    const height = Math.max(0, Math.round(editing.height - (viewport?.height ?? G.innerHeight)));
    editing.field.style.top = Math.max(8, (viewport?.offsetTop || 0) + (safe.top || 0) + 8) + 'px';
    if (height !== editing.reported) {
      editing.reported = height;
      emit('keyboardHeightChange', { height });
    }
  }
  G.visualViewport?.addEventListener('resize', keyboardHeight);
  G.visualViewport?.addEventListener('scroll', keyboardHeight);
  G.addEventListener('resize', keyboardHeight);
  G.addEventListener('pagehide', () => {
    cancelSpeech();
    closeCamera(camera, 'hide');
    closeMotion('hide');
    closeTilt('hide');
    endEditing();
    closed = true;
    for (const controller of assetReads) controller.abort();
    assetReads.clear();
    packAssets.clear();
    jsonSources.clear();
  });
  wx.showKeyboard = (o = {}) => {
    if (paused || closed || editing || !started) return done('showKeyboard', o, null, 'unavailable');
    const field = makeElement.call(document, o.multiple ? 'textarea' : 'input');
    field.autocomplete = 'off';
    field.spellcheck = false;
    field.maxLength = Number.isInteger(o.maxLength) && o.maxLength > 0 ? Math.min(10000, o.maxLength) : 140;
    field.placeholder = String(o.placeholder ?? '');
    field.enterKeyHint = ['done', 'send', 'go', 'next', 'search'].includes(o.confirmType) ? o.confirmType : 'done';
    field.value = keyboardValue(field, o.defaultValue);
    Object.assign(field.style, {
      position: 'fixed', left: '4%', width: '92%', boxSizing: 'border-box', zIndex: '2147483647',
      padding: '12px', font: '17px/1.4 system-ui', border: '2px solid #63c3bb', borderRadius: '12px',
      color: '#122535', backgroundColor: '#fffdf5', userSelect: 'text', webkitUserSelect: 'text', touchAction: 'auto',
    });
    const current = { field, height: G.visualViewport?.height ?? G.innerHeight };
    editing = current;
    let composing = false;
    const publish = () => {
      if (editing !== current || composing) return;
      const value = keyboardValue(field, field.value);
      if (field.value !== value) field.value = value;
      if (current.last === value) return;
      current.last = value;
      emit('keyboardInput', { value });
    };
    field.addEventListener('compositionstart', () => { composing = true; });
    field.addEventListener('compositionend', () => { composing = false; publish(); });
    field.addEventListener('input', (event) => { if (!event.isComposing) publish(); });
    field.addEventListener('keydown', (event) => {
      if (editing !== current || composing || event.isComposing || event.keyCode === 229) return;
      if (event.key === 'Escape') endEditing();
      if (event.key !== 'Enter' || o.multiple) return;
      event.preventDefault();
      emit('keyboardConfirm', { value: keyboardValue(field, field.value) });
      if (!o.confirmHold && editing === current) endEditing();
    });
    field.addEventListener('blur', () => { if (editing === current) endEditing(); });
    document.body.appendChild(field);
    keyboardHeight();
    field.focus({ preventScroll: true });
    if (document.activeElement !== field) {
      endEditing();
      return done('showKeyboard', o, null, 'focus failed');
    }
    done('showKeyboard', o);
  };
  wx.updateKeyboard = (o = {}) => {
    if (!editing) return done('updateKeyboard', o, null, 'not visible');
    const { field } = editing;
    field.value = keyboardValue(field, o.value);
    editing.last = field.value;
    done('updateKeyboard', o);
  };
  wx.hideKeyboard = (o = {}) => {
    endEditing();
    done('hideKeyboard', o);
  };
  wx.createCanvas = () => {
    if (screen) return nativeCanvas(G.innerWidth || 300, G.innerHeight || 150);
    screen = document.getElementById('screen');
    screen.width = Math.max(1, Math.floor(G.innerWidth || 300));
    screen.height = Math.max(1, Math.floor(G.innerHeight || 150));
    screen.destroy = () => {};
    return screen;
  };
  wx.setPlayerControls = (controls) => {
    const focused = document.activeElement;
    const previous = playerControls.findIndex((button) => button === focused);
    const label = previous >= 0 ? playerControls[previous].getAttribute('aria-label') : null;
    for (const button of playerControls) button.remove();
    playerControls = [];
    for (const item of controls.slice(0, 20)) {
      if (typeof item.label !== 'string' || typeof item.run !== 'function' ||
          ![item.x, item.y, item.width, item.height].every(Number.isFinite)) continue;
      const button = makeElement.call(document, 'button');
      button.type = 'button';
      button.setAttribute('aria-label', item.label);
      Object.assign(button.style, {
        position: 'fixed', left: item.x + 'px', top: item.y + 'px', width: item.width + 'px', height: item.height + 'px',
        padding: '0', border: '0', background: 'transparent', color: 'transparent', pointerEvents: 'none', zIndex: '2',
      });
      button.addEventListener('click', () => { if (!closed && !paused && started) { wakeAudio(); invoke(item.run); } });
      document.body.appendChild(button);
      playerControls.push(button);
    }
    if (label) (playerControls.find((button) => button.getAttribute('aria-label') === label) || playerControls[0])?.focus({ preventScroll: true });
  };
  wx.createOffscreenCanvas = (arg = {}, w, h) => {
    if (typeof arg === 'string') arg = { type: arg, width: w, height: h };
    const cv = nativeCanvas(arg.width, arg.height);
    const getContext = cv.getContext.bind(cv);
    cv.getContext = (type, ...options) => {
      try { return getContext(type, ...options); }
      catch (error) {
        if (type === 'webgl' || type === 'webgl2') return null;
        throw error;
      }
    };
    if (arg.type) cv.getContext(arg.type === 'webgl' || arg.type === 'webgl2' ? arg.type : '2d');
    return cv;
  };
  if (assetRuntime) wx.readPackJSON = async (path) => {
    if (closed || !jsonSourcesReady || typeof path !== 'string' || path.length > 160 || !jsonPath.test(path) || !jsonSources.has(path))
      throw new Error('Pack JSON unavailable');
    const text = jsonSources.get(path);
    await Promise.resolve();
    if (closed) throw new Error('Pack JSON unavailable');
    return parseJSON(text);
  };
  if (assetRuntime || godot) wx.readPackAsset = async (path) => {
    const asset = typeof path === 'string' && packAssets.get(path);
    if (closed || !asset || assetReads.size >= 2) throw new Error('Pack asset unavailable');
    const controller = new AbortController();
    assetReads.add(controller);
    const deadline = nativeTimeout(() => controller.abort(), 15000);
    try {
      if (launch.assets) {
        const url = Object.hasOwn(launch.assets, path) && launch.assets[path];
        const prefix = 'data:' + asset.type + ';base64,';
        if (typeof url !== 'string' || !url.startsWith(prefix) || url.length - prefix.length !== Math.ceil(asset.bytes / 3) * 4)
          throw new Error('Invalid pack asset');
        const text = G.atob(url.slice(prefix.length));
        if (closed || controller.signal.aborted || text.length !== asset.bytes) throw new Error('Pack asset unavailable');
        return Uint8Array.from(text, (value) => value.charCodeAt(0)).buffer;
      }
      if (!nativeFetch || typeof launch.packOrigin !== 'string' || !/^(?:impo-game:\/\/g[0-9a-f]{32}|https:\/\/g[0-9a-f]{32}\.invalid)$/.test(launch.packOrigin))
        throw new Error('Pack asset unavailable');
      const response = await nativeFetch(launch.packOrigin + '/pack/' + path, {
        method: 'GET', credentials: 'omit', cache: 'no-store', redirect: 'error', signal: controller.signal,
      });
      if (!response.ok || response.redirected || response.headers.get('Content-Type')?.split(';')[0] !== asset.type)
        throw new Error('Invalid pack asset');
      const length = response.headers.get('Content-Length');
      if (length !== null && Number(length) !== asset.bytes) throw new Error('Invalid pack asset');
      const result = new Uint8Array(asset.bytes);
      let offset = 0;
      if (!response.body?.getReader) throw new Error('Pack asset stream unavailable');
      const reader = response.body.getReader();
      try {
        while (true) {
          const { done, value } = await reader.read();
          if (closed || controller.signal.aborted) throw new Error('Pack asset unavailable');
          if (done) break;
          if (value.length > result.length - offset) throw new Error('Invalid pack asset');
          result.set(value, offset);
          offset += value.length;
        }
        if (offset !== result.length) throw new Error('Invalid pack asset');
        return result.buffer;
      } finally { await reader.cancel().catch(() => {}); }
    } finally {
      controller.abort();
      nativeClearTimeout(deadline);
      assetReads.delete(controller);
    }
  };
  wx.createImage = () => gameImage();
  wx.getImageInfo = (o = {}) => {
    const img = gameImage();
    img.onload = () => done('getImageInfo', o, { width: img.width, height: img.height, path: o.src });
    img.onerror = () => done('getImageInfo', o, null, 'image unavailable');
    img.src = o.src;
  };
  const speechQueue = [];
  const tones = new Map([
    ['neutral', [1, 1]],
    ['calm', [0.9, 0.96]],
    ['bright', [1.06, 1.08]],
    ['serious', [0.96, 0.91]],
  ]);
  const nativeSpeech = launch.nativeSpeech === true;
  let browserSpeech, speaking, interrupted = false;
  try {
    if (!nativeSpeech && G.SpeechSynthesisUtterance) browserSpeech = G.speechSynthesis;
  } catch {}
  function speechOptions(o) {
    const text = typeof o?.text === 'string' && o.text.trim();
    const lang = o?.lang ?? launch.options?.extConfig?.language ?? launch.language ?? 'en';
    const gender = o?.voice?.gender ?? 'any';
    const tone = o?.voice?.tone ?? 'neutral';
    const rate = o?.rate ?? 1, pitch = o?.pitch ?? 1;
    if (!text || text.length > 512 || typeof lang !== 'string' || !/^[a-z]{2,3}(?:-[a-z0-9]{2,8}){0,3}$/i.test(lang) ||
        (o.voice != null && (typeof o.voice !== 'object' || Array.isArray(o.voice))) ||
        !['any', 'female', 'male'].includes(gender) || !tones.has(tone) ||
        !Number.isFinite(rate) || rate < 0.5 || rate > 2 || !Number.isFinite(pitch) || pitch < 0.5 || pitch > 2) return;
    const [speed, height] = tones.get(tone);
    const clamp = (v) => Math.min(2, Math.max(0.5, v));
    const tag = lang.replace(/^zh-Hans$/i, 'zh-CN').replace(/^zh-Hant$/i, 'zh-TW');
    return { text, lang: tag, gender, tone, rate: clamp(rate * speed), pitch: clamp(pitch * height) };
  }
  function finishSpeech(item, error) {
    if (speaking !== item) return;
    speaking = null;
    nativeClearTimeout(item.timer);
    item.cleanup?.();
    defer(() => done('speakText', item.options, null, error));
    defer(nextSpeech);
  }
  function cancelSpeech() {
    const queued = speechQueue.splice(0);
    if (speaking) {
      const item = speaking;
      finishSpeech(item, 'cancelled');
      item.cancel?.();
    }
    for (const item of queued) defer(() => done('speakText', item.options, null, 'cancelled'));
  }
  function speakInBrowser(item) {
    const { text, lang, gender, rate, pitch } = item.params;
    const synth = browserSpeech;
    const select = () => {
      if (speaking !== item || item.utterance) return;
      try {
        const tag = lang.toLowerCase();
        const base = tag.split('-')[0];
        let best, score = -1;
        for (const voice of synth.getVoices()) {
          const code = voice.lang.toLowerCase().replaceAll('_', '-');
          if (!voice.localService || code.split('-')[0] !== base) continue;
          const hint = /(?:^|[^a-z])(female|male)(?:[^a-z]|$)/i.exec(voice.name)?.[1]?.toLowerCase();
          const rank = (code === tag ? 8 : 0) + (hint === gender ? 4 : 0) + (voice.default ? 1 : 0);
          if (rank > score) { best = voice; score = rank; }
        }
        if (!best) return;
        const u = new G.SpeechSynthesisUtterance(text);
        item.utterance = u;
        u.voice = best;
        u.lang = best.lang;
        u.rate = rate;
        u.pitch = pitch;
        u.onend = () => finishSpeech(item);
        u.onerror = () => finishSpeech(item, 'unavailable');
        item.cancel = () => synth.cancel();
        synth.speak(u);
      } catch { finishSpeech(item, 'unavailable'); }
    };
    const wait = nativeTimeout(() => {
      if (!item.utterance) finishSpeech(item, 'unavailable');
    }, 2000);
    item.cleanup = () => {
      nativeClearTimeout(wait);
      synth.removeEventListener?.('voiceschanged', select);
      if (item.utterance) item.utterance.onend = item.utterance.onerror = null;
    };
    synth.addEventListener?.('voiceschanged', select);
    select();
  }
  function nextSpeech() {
    if (speaking || !speechQueue.length || paused || closed || interrupted) return;
    const item = speaking = speechQueue.shift();
    item.timer = nativeTimeout(() => {
      if (speaking !== item) return;
      finishSpeech(item, 'timeout');
      item.cancel?.();
    }, Math.min(240000, 15000 + item.params.text.length * 450 / item.params.rate));
    try {
      if (!nativeSpeech) return speakInBrowser(item);
      const key = seq++;
      callbacks.set(key, (_, error) => finishSpeech(item, error));
      item.cleanup = () => callbacks.delete(key);
      item.cancel = () => post({ t: 'stopSpeaking' });
      post({ t: 'service', name: 'speakText', key, params: item.params });
    } catch { finishSpeech(item, 'unavailable'); }
  }
  wx.speakText = (options) => {
    const params = speechOptions(options);
    const error = !params ? 'invalid options' :
      !started || paused || interrupted || closed || (!nativeSpeech && !browserSpeech) ? 'unavailable' :
      speechQueue.length >= 15 ? 'queue full' : null;
    if (error) return defer(() => done('speakText', options, null, error));
    speechQueue.push({ params, options });
    nextSpeech();
  };
  wx.stopSpeaking = (options) => {
    cancelSpeech();
    defer(() => done('stopSpeaking', options));
  };
  // One request or one open camera for this page. Every end goes through closeCamera, also a refusal and a late answer.
  let camera = null, tapped = -Infinity;
  const cameraSide = 640, cameraReasons = ['denied', 'unavailable', 'busy', 'gesture', 'cancelled'];
  if (cameraMode || motion || tilt)
    for (const kind of ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'click', 'keydown'])
      G.addEventListener(kind, (event) => { if (event.isTrusted) tapped = performance.now(); }, { capture: true, passive: true });
  // Godot hears a touch on its canvas one frame later. A key or another element is no tap for its tilt.
  if (godotTilt)
    for (const kind of ['touchstart', 'touchend', 'pointerdown', 'pointerup'])
      G.addEventListener(kind, (event) => {
        if (event.isTrusted && event.target === screen && !paused && !warming) tapped = performance.now();
      }, { capture: true, passive: true });
  let tiltInput;
  function closeTilt(reason) {
    // A tap from before an interruption must not start the tilt of a Godot toy after it.
    if (godotTilt && reason) tapped = -Infinity;
    const item = tiltInput;
    if (!item) return;
    tiltInput = undefined;
    callbacks.delete(item.key);
    clearInterval(item.watch);
    post({ t: 'tiltClose', key: item.key });
    if (reason) invoke(item.live ? item.opts.stop : item.opts.fail, { reason });
  }
  const openTilt = (opts = {}) => {
    const reason = !started || warming || closed || paused ? 'unavailable' : tiltInput ? 'busy' :
      performance.now() - tapped > 3000 ? 'gesture' : null;
    if (reason) {
      defer(() => invoke(opts.fail, { reason }));
      return Object.freeze({ destroy() {}, center() {} });
    }
    tapped = -Infinity;
    const item = tiltInput = { key: seq++, opts, live: false, at: performance.now() };
    item.watch = setInterval(() => {
      if (tiltInput === item && performance.now() - item.at > 1800) closeTilt('unavailable');
    }, 500);
    callbacks.set(item.key, (_, error) => {
      if (tiltInput !== item) return;
      if (error) return closeTilt('unavailable');
      item.live = true;
      invoke(opts.success, {});
    });
    post({ t: 'service', key: item.key, name: 'createTiltControl', params: {} });
    return Object.freeze({
      center() { if (tiltInput === item && item.live) post({ t: 'tiltCenter', key: item.key }); },
      destroy() { if (tiltInput === item) closeTilt(); },
    });
  };
  if (tilt) wx.createTiltControl = openTilt;
  // Godot polls properties. They read the open control itself, so whatever closes it also clears them.
  function godotTiltMembers() {
    let control, failed = false;
    const ended = (item, { reason }) => { if (item === control) failed = reason !== 'hide' && reason !== 'ended'; };
    return Object.getOwnPropertyDescriptors({
      tiltAvailable: true,
      get tiltState() { return tiltInput ? (tiltInput.point ? 2 : 1) : failed ? -1 : 0; },
      get tiltX() { return tiltInput?.point?.x ?? 0; },
      get tiltY() { return tiltInput?.point?.y ?? 0; },
      startTilt() {
        if (tiltInput) return;
        const item = control = openTilt({
          change({ x, y }) { tiltInput.point = { x, y }; },
          fail: (why) => ended(item, why),
          stop: (why) => ended(item, why),
        });
        failed = !tiltInput;
      },
      centerTilt() { control?.center(); },
      stopTilt() {
        control?.destroy();
        control = undefined;
        failed = false;
      },
    });
  }
  let motionRun;
  function closeMotion(reason) {
    const item = motionRun;
    if (!item) return;
    motionRun = undefined;
    callbacks.delete(item.key);
    post({ t: 'motionClose', key: item.key });
    if (reason) invoke(item.live ? item.opts.stop : item.opts.fail, { reason });
  }
  if (motion) wx.createFaceMotion = (opts = {}) => {
    const reason = !started || paused || closed ? 'unavailable' : motionRun ? 'busy' :
      performance.now() - tapped > 3000 ? 'gesture' : null;
    if (reason) {
      defer(() => invoke(opts.fail, { reason }));
      return Object.freeze({ destroy() {} });
    }
    tapped = -Infinity;
    const item = motionRun = { key: seq++, opts, live: false, sample: -Infinity, hitAt: -Infinity };
    callbacks.set(item.key, (_, error) => {
      if (item !== motionRun) return;
      if (error) return closeMotion(cameraReasons.includes(error.message) ? error.message : 'unavailable');
      item.live = true;
      invoke(opts.success, { action: motion });
    });
    post({ t: 'service', name: 'createFaceMotion', key: item.key, params: {} });
    return Object.freeze({
      destroy() { if (motionRun === item) closeMotion(); },
      ...(launch.faceMotionHit === true && { hit() {
        const now = performance.now();
        if (motionRun !== item || !item.live || paused || closed || now - item.sample > 500 || now - item.hitAt < 240) return;
        item.hitAt = now;
        try { post({ t: 'motionHit', key: item.key }); } catch { /* Host departed. */ }
      } }),
    });
  };
  function cameraFailed(item, reason) {
    const result = { errMsg: 'createCamera:fail ' + reason, errno: -1, reason };
    defer(() => {
      invoke(item.options.fail, result);
      invoke(item.options.complete, result);
    });
  }
  function stopStream(stream) {
    for (const track of stream?.getTracks() || []) {
      track.onended = track.onmute = null;
      track.stop();
    }
  }
  function closeCamera(item, stopped, failed = 'cancelled') {
    if (!item || camera !== item) return;
    camera = null;
    callbacks.delete(item.key);
    nativeClearTimeout(item.timer);
    stopStream(item.stream);
    if (item.video) item.video.srcObject = null;
    item.picture = null;
    item.canvas.width = item.canvas.height = 1;
    post({ t: 'camera', key: item.key, on: false });
    if (!item.open) cameraFailed(item, failed);
    else if (stopped) for (const listener of [...item.stops]) invoke(listener, { reason: stopped });
  }
  async function openStream(item) {
    let stream;
    try {
      stream = await openMedia({ audio: false, video: {
        facingMode: { ideal: item.facing }, width: { ideal: cameraSide }, height: { ideal: 480 }, frameRate: { ideal: 30 },
      } });
    } catch (error) {
      return closeCamera(item, null, { NotAllowedError: 'denied', NotReadableError: 'busy', AbortError: 'busy' }[error?.name] || 'unavailable');
    }
    if (camera !== item) return stopStream(stream);
    item.stream = stream;
    for (const track of stream.getTracks()) track.onended = () => closeCamera(item, 'ended', 'unavailable');
    const video = item.video = makeElement.call(document, 'video');
    video.muted = video.autoplay = video.playsInline = true;
    video.srcObject = stream;
    video.play().catch(() => {});
  }
  function cameraPicture({ key, width, height, pixels }) {
    if (camera?.key !== key || !camera.agreed || closed) return;
    if (!(width > 0 && height > 0 && Math.max(width, height) <= cameraSide) || pixels.byteLength !== width * height * 4)
      return closeCamera(camera, 'ended', 'unavailable');
    camera.picture = new ImageData(new Uint8ClampedArray(pixels), width, height);
  }
  function drawCamera(item, now) {
    const { video, picture, canvas } = item;
    const width = picture ? picture.width : video?.readyState >= 2 ? video.videoWidth : 0;
    const height = picture ? picture.height : video?.videoHeight;
    // The same picture of the camera counts once. A web view that does not tell the time of its video still gets five a second.
    if (!width || !height || now - item.drawn < (video && video.currentTime === item.time ? 200 : 30)) return;
    item.drawn = now;
    item.time = video?.currentTime;
    try {
      const scale = Math.min(1, cameraSide / Math.max(width, height));
      const w = Math.max(1, Math.round(width * scale)), h = Math.max(1, Math.round(height * scale));
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w;
        canvas.height = h;
      }
      if (picture) item.context.putImageData(picture, 0, 0);
      else item.context.drawImage(video, 0, 0, w, h);
    } catch {
      return closeCamera(item, 'ended', 'unavailable');
    }
    if (picture) {
      item.picture = null;
      post({ t: 'cameraNext', key: item.key });
    }
    item.frame++;
    if (item.open) return;
    item.open = true;
    nativeClearTimeout(item.timer);
    for (const track of item.stream?.getTracks() || []) track.onmute = track.onended;
    post({ t: 'camera', key: item.key, on: true });
    const result = { errMsg: 'createCamera:ok' };
    defer(() => {
      invoke(item.options.success, result);
      invoke(item.options.complete, result);
    });
  }
  function createCamera(options) {
    const canvas = nativeCanvas(1, 1);
    const item = {
      options: options || {}, facing: options?.devicePosition === 'back' ? 'environment' : 'user', key: seq++,
      canvas, context: canvas.getContext('2d'), stops: new Set(), frame: 0, drawn: -Infinity, open: false, agreed: false,
    };
    const handle = Object.freeze({
      canvas,
      get frame() { return item.frame; },
      onStop(listener) {
        if (typeof listener !== 'function') throw new TypeError('A listener must be a function');
        item.stops.add(listener);
      },
      offStop(listener) {
        if (listener) item.stops.delete(listener);
        else item.stops.clear();
      },
      destroy: () => closeCamera(item),
    });
    const refusal = !started || paused || closed || (cameraMode === 'page' && !openMedia) ? 'unavailable' : camera ? 'busy' :
      performance.now() - tapped > 3000 ? 'gesture' : null;
    if (refusal) {
      cameraFailed(item, refusal);
      return handle;
    }
    // One tap opens one question.
    tapped = -Infinity;
    camera = item;
    callbacks.set(item.key, (_, error) => {
      if (camera !== item) return;
      if (error) return closeCamera(item, null, cameraReasons.includes(error.message) ? error.message : 'unavailable');
      item.agreed = true;
      item.timer = nativeTimeout(() => closeCamera(item, null, 'unavailable'), 15000);
      if (cameraMode === 'page') void openStream(item);
    });
    post({ t: 'service', name: 'createCamera', key: item.key, params: { facing: item.facing } });
    return handle;
  }
  async function readModel(name) {
    const size = tracking && Object.hasOwn(trackingModels[tracking], name) && trackingModels[tracking][name];
    if (closed || !size || modelWaits.has(name)) throw new Error('Model unavailable');
    let deadline;
    try {
      let bytes;
      if (typeof launch.packOrigin === 'string') {
        if (!nativeFetch || !/^(?:impo-game:\/\/g[0-9a-f]{32}|https:\/\/g[0-9a-f]{32}\.invalid)$/.test(launch.packOrigin)) throw new Error('Model unavailable');
        modelWaits.set(name, null);
        const response = await nativeFetch(launch.packOrigin + '/engine/' + name + '.bin', { credentials: 'omit', cache: 'no-store', redirect: 'error' });
        if (!response.ok || response.redirected) throw new Error('Model unavailable');
        bytes = await response.arrayBuffer();
      } else {
        bytes = await new Promise((resolve, reject) => {
          modelWaits.set(name, resolve);
          deadline = nativeTimeout(() => reject(new Error('Model unavailable')), 60000);
          post({ t: 'model', name });
        });
      }
      if (closed || bytes.byteLength !== size) throw new Error('Model unavailable');
      return bytes;
    } finally {
      nativeClearTimeout(deadline);
      modelWaits.delete(name);
    }
  }
  function createTracking({ hands = 1 } = {}) {
    if (closed || !trackingEngine) throw new Error('Tracking unavailable');
    const host = {
      canIUse: (name) => name === 'createCamera' && !!cameraMode, readModel,
      getWindowInfo: () => wx.getWindowInfo(), createOffscreenCanvas: (options) => wx.createOffscreenCanvas(options),
    };
    if (cameraMode) host.createCamera = createCamera;
    return trackingEngine(host, tracking, hands);
  }
  if (tracking) G.__igTracking = (load) => {
    if (started || trackingEngine) return;
    trackingEngine = load();
    try { delete G.__igTracking; } catch {}
  };
  wx.createWebAudioContext = (o) => {
    const Context = G.AudioContext || G.webkitAudioContext;
    const context = new Context(o);
    const oscillator = context.createOscillator.bind(context);
    context.createOscillator = () => {
      oscillators++;
      return oscillator();
    };
    contexts.add(context);
    if (paused) context.suspend?.().catch(() => {});
    return context;
  };
  for (const name of [
    'loadFont',
    'canvasToTempFilePath',
    'canvasToTempFilePathSync',
    'createInnerAudioContext',
    'getFileSystemManager',
    'request',
    'downloadFile',
    'uploadFile',
    'connectSocket',
    'createUDPSocket',
    'createTCPSocket',
    'createWorker',
    'getOpenDataContext',
    'getSharedCanvas',
    'createVideo',
    'createVideoDecoder',
    'createCamera',
    'createMediaAudioPlayer',
    'getRecorderManager',
    'createRewardedVideoAd',
    'createInterstitialAd',
    'createBannerAd',
    'createUserInfoButton',
    'createFeedbackButton',
    'createGameClubButton',
    'startAccelerometer',
    'startGyroscope',
    'startCompass',
    'startDeviceMotionListening',
  ])
    wx[name] = unavailable;
  if (cameraMode) wx.createCamera = createCamera;
  for (const name of ['stopAccelerometer', 'stopGyroscope', 'stopCompass', 'stopDeviceMotionListening'])
    wx[name] = (o = {}) => asyncCall(name, o, () => ({}));
  const hosted = [
    'reportAnalytics',
    'reportPerformance',
    'reportMonitor',
    'setDeviceOrientation',
    'login',
    'checkSession',
    'getUserInfo',
    'getUserProfile',
    'getSetting',
    'openSetting',
    'authorize',
    'chooseImage',
    'chooseMedia',
    'chooseMessageFile',
    'previewImage',
    'saveImageToPhotosAlbum',
    'saveVideoToPhotosAlbum',
    'getClipboardData',
    'setClipboardData',
    'showModal',
    'showActionSheet',
    'showToast',
    'hideToast',
    'showLoading',
    'hideLoading',
    'getLocation',
    'openLocation',
    'scanCode',
    'setScreenBrightness',
    'getScreenBrightness',
    'setKeepScreenOn',
    'showShareMenu',
    'hideShareMenu',
    'updateShareMenu',
    'getShareInfo',
    'shareAppMessage',
    'shareToWeRun',
    'getFriendCloudStorage',
    'getGroupCloudStorage',
    'getUserCloudStorage',
    'setUserCloudStorage',
    'removeUserCloudStorage',
    'getOpenDataContextInfo',
    'navigateToMiniProgram',
    'navigateBackMiniProgram',
    'restartMiniProgram',
    'getWeRunData',
    'getPrivacySetting',
    'requirePrivacyAuthorize',
    'openPrivacyContract',
    'requestMidasPayment',
    'requestPayment',
    'openCustomerServiceConversation',
    'getPhoneNumber',
    'openDocument',
    'makePhoneCall',
    'requestSubscribeMessage',
    'showRedDot',
    'hideRedDot',
    'getLocalIPAddress',
    'reportScene',
    'openChannelsActivity',
    'joinVoIPChat',
    'exitVoIPChat',
    'updateVoIPChatMuteConfig',
    'getGroupEnterInfo',
    'getWXDeviceBenchmarkInfo',
    'getNetworkType',
    'getBatteryInfo',
    'setInnerAudioOption',
  ];
  for (const name of hosted) wx[name] = (o = {}) => service(name, o);
  wx.reportAnalytics = (event, data = {}) => service('reportAnalytics', {}, { event, data });
  wx.reportMonitor = (id, value) => service('reportMonitor', {}, { id, value });
  wx.reportPerformance = (id, value, dimensions) => service('reportPerformance', {}, { id, value, dimensions });
  wx.canIUse = (name) => {
    if (typeof name !== 'string') return false;
    if (name === 'createFaceMotion.hit') return !!motion && launch.faceMotionHit === true;
    if (name.startsWith('experimental.')) return typeof wx.experimental[name.slice(13)] === 'function';
    const root = name.split(/[.>]/)[0];
    if ((root === 'speakText' || root === 'stopSpeaking') && !nativeSpeech && !browserSpeech) return false;
    if (hosted.includes(root)) return false;
    if (wx[root] === unavailable) return false;
    return typeof wx[root] === 'function' && name === root;
  };
  let cloudConfig = {};
  wx.cloud = {
    init(o = {}) {
      cloudConfig = { env: o.env, traceUser: !!o.traceUser };
    },
  };
  for (const method of ['callFunction', 'downloadFile', 'uploadFile', 'getTempFileURL', 'deleteFile']) {
    wx.cloud[method] = (o = {}) => {
      const name = 'cloud.' + method,
        params = { ...o, config: { ...cloudConfig, ...o.config } };
      if (typeof o.success === 'function' || typeof o.fail === 'function' || typeof o.complete === 'function')
        return service(name, o, params);
      return new Promise((resolve, reject) => service(name, { success: resolve, fail: reject }, params));
    };
  }
  const promiseMethods = [
    'authorize',
    'checkSession',
    'chooseImage',
    'chooseMedia',
    'chooseMessageFile',
    'clearStorage',
    'exitMiniProgram',
    'exitVoIPChat',
    'getBatteryInfo',
    'getClipboardData',
    'getExtConfig',
    'getLocation',
    'getNetworkType',
    'getScreenBrightness',
    'getSetting',
    'getShareInfo',
    'getStorage',
    'getStorageInfo',
    'getSystemInfo',
    'getUserInfo',
    'getWeRunData',
    'hideKeyboard',
    'hideLoading',
    'hideShareMenu',
    'hideToast',
    'joinVoIPChat',
    'login',
    'navigateBackMiniProgram',
    'navigateToMiniProgram',
    'openCustomerServiceConversation',
    'openSetting',
    'previewImage',
    'removeStorage',
    'removeUserCloudStorage',
    'requestMidasPayment',
    'requestSubscribeMessage',
    'saveImageToPhotosAlbum',
    'scanCode',
    'setClipboardData',
    'setEnableDebug',
    'setInnerAudioOption',
    'setKeepScreenOn',
    'setScreenBrightness',
    'setStorage',
    'setUserCloudStorage',
    'showActionSheet',
    'showKeyboard',
    'showLoading',
    'showModal',
    'showShareMenu',
    'showToast',
    'stopAccelerometer',
    'stopCompass',
    'stopDeviceMotionListening',
    'stopGyroscope',
    'updateKeyboard',
    'updateShareMenu',
    'updateVoIPChatMuteConfig',
    'speakText',
    'stopSpeaking',
    'vibrateLong',
    'vibrateShort',
  ];
  for (const name of promiseMethods) {
    const fn = wx[name];
    if (typeof fn !== 'function') continue;
    wx[name] = function (options = {}) {
      if (['success', 'fail', 'complete'].some((key) => typeof options?.[key] === 'function')) {
        fn.call(this, options);
        return;
      }
      return new Promise((resolve, reject) => fn.call(this, { ...options, success: resolve, fail: reject }));
    };
  }
  const modelBytes = 1500000;
  function modelPart(part) {
    if (typeof part === 'string') return { type: 'input_text', text: part };
    let canvas = part;
    if (part instanceof HTMLImageElement) {
      canvas = nativeCanvas(part.naturalWidth, part.naturalHeight);
      canvas.getContext('2d').drawImage(part, 0, 0);
    }
    if (!(canvas instanceof HTMLCanvasElement)) throw new TypeError('llm: input is text, a canvas or an image');
    const picture = canvasURL.call(canvas, 'image/png');
    return { type: 'input_image', image_url: picture.length > modelBytes / 2 ? canvasURL.call(canvas, 'image/jpeg', 0.85) : picture };
  }
  /** One question to a model for the signed-in player. The server decides which toys may ask. */
  async function llm({ model, instructions, input } = {}) {
    const failed = (code) => Object.assign(new Error('llm: ' + code), { code });
    const id = Array.from(G.crypto.getRandomValues(new Uint8Array(16)), (n) => n.toString(16).padStart(2, '0')).join('');
    let request = { id, ...(model !== undefined && { model }), instructions, input: (Array.isArray(input) ? input : [input]).map(modelPart) };
    if (JSON.stringify(request).length > modelBytes) throw failed('too_large');
    // The first answer can wait for a sign-in, so the clock starts after it.
    for (let lost = 0, until = Infinity; ; ) {
      const { status, text } = await new Promise((resolve) => service('plugin:llm', { success: resolve, fail: resolve }, request));
      if (status === 'ok' && typeof text === 'string') return { text };
      if (status === 'limit' || status === 'cancelled') throw failed(status);
      until = Math.min(until, Date.now() + 120000);
      // Once the server has the question, a lost connection only repeats the look at its answer.
      if (status === 'pending') { request = { id }; lost = 0; }
      else if (request.input || status === 'failed' || ++lost > 3) throw failed('unavailable');
      if (Date.now() > until) throw failed('unavailable');
      await new Promise((resolve) => nativeTimeout(resolve, 1500));
    }
  }
  // Inputs whose shape can still change. The public SDK does not describe them.
  wx.experimental = Object.freeze({
    experimental: true,
    ...(!godot && { llm }),
    ...(tracking && { createTracking }),
    ...(cameraMode && { createCamera }),
    ...(motion && { createFaceMotion: wx.createFaceMotion }),
    ...(tilt && { createTiltControl: wx.createTiltControl }),
  });
  Object.defineProperty(G, 'wx', { value: wx, writable: false, configurable: false });

  G.__igDefine = (path, fn) => {
    if (!started && !defined.has(path)) defined.set(path, { fn });
  };
  G.__igDefineJson = (path, text) => {
    if (!started && !defined.has(path)) defined.set(path, { text });
  };
  G.__igMetrics = () => ({
    frames,
    fps: currentFPS,
    targetFPS: fps,
    paused,
    started,
    clock: Math.round(clock),
    audio: [...contexts].map((c) => ({ state: c.state, time: Math.round(c.currentTime * 1000) / 1000 })),
    oscillators,
    touches: points.size,
    touchEvents,
    hides,
    shows,
    calls: { ...calls },
    timers: timers.size,
    canvas: screen ? [screen.width, screen.height] : null,
    window: (({ windowWidth, windowHeight, pixelRatio, safeArea }) => ({ windowWidth, windowHeight, pixelRatio, safeArea }))(info()),
  });
  function bootGodot() {
    screen = document.getElementById('screen');
    const inline = launch.engine;
    const path = inline ? 'godot' : '/engine/godot';
    const clockNow = () => (paused ? pausedAt : performance.now()) - pausedTotal;
    Object.defineProperty(G, 'performance', {
      value: Object.freeze({ now: clockNow, timeOrigin: performance.timeOrigin, mark() {}, measure() {}, getEntriesByName: () => [] }),
      writable: false, configurable: false,
    });
    for (const name of ['AudioContext', 'webkitAudioContext']) {
      const Native = G[name];
      if (typeof Native !== 'function') continue;
      G[name] = class extends Native {
        constructor(options) {
          super(options);
          contexts.add(this);
          if (paused) super.suspend().catch(() => {});
        }
      };
    }
    // Android System WebView says "Version/4.0", which the engine reads as a Safari from 2010.
    const agent = navigator.userAgent.replace(/ Version\/4\.0(?= Chrome\/)/, '');
    Object.defineProperty(navigator, 'userAgent', { value: agent });
    let engineReady;
    if (inline) {
      const addModule = G.AudioWorklet?.prototype.addModule;
      if (addModule) G.AudioWorklet.prototype.addModule = function (file, options) {
        const source = Object.hasOwn(inline.worklets, file) && inline.worklets[file];
        if (typeof source !== 'string') return Promise.reject(new Error('Unknown audio worklet'));
        const url = URL.createObjectURL(new Blob([source], { type: 'text/javascript' }));
        return addModule.call(this, url, options).finally(() => URL.revokeObjectURL(url));
      };
      engineReady = new Promise((resolve) => { engineBytes = resolve; });
      post({ t: 'engine' });
    }
    G.fetch = (input, init) => {
      if (input === 'game.pck') return wx.readPackAsset('assets/game.bin').then((bytes) => new Response(bytes));
      if (inline && input === 'godot.wasm')
        return engineReady.then((bytes) => new Response(bytes, { headers: { 'Content-Type': 'application/wasm' } }));
      return nativeFetch(input, init);
    };
    let settled = false;
    const ready = () => {
      if (settled || closed) return;
      settled = true;
      warming = false;
      post({ t: 'started' });
      if (pauseWaiting) pause();
      port.warming = false;
    };
    const edge = (side) => {
      const { windowWidth: w, windowHeight: h, safeArea } = info();
      const value = { top: safeArea.top / h, bottom: 1 - safeArea.bottom / h, left: safeArea.left / w, right: 1 - safeArea.right / w }[side];
      return Number.isFinite(value) ? value : 0;
    };
    const toymix = {
      ready,
      edge,
      saved: () => String(wx.getStorageSync('godot') || ''),
      save: (text) => { storeSet('godot', String(text)); },
      vibrate: (type) => {
        if (type === 'long') wx.vibrateLong({ complete() {} });
        else wx.vibrateShort({ type: String(type), complete() {} });
      },
      finish: (score) => { wx.invoke('finish', { score: Number(score) }); },
    };
    if (godotTilt) Object.defineProperties(toymix, godotTiltMembers());
    Object.defineProperty(G, 'toymix', { writable: false, configurable: false, value: Object.freeze(toymix) });
    warming = started = true;
    epoch = sampleAt = performance.now();
    schedule();
    const engine = new Engine({
      executable: path, mainPack: 'game.pck', canvas: screen, canvasResizePolicy: 2, focusCanvas: true, persistentPaths: [],
      args: ['--', '--language=' + launch.language],
      onPrint() {}, onPrintError: (...text) => G.console.warn(...text),
      onExit: () => {
        closeTilt();
        report(new Error('Godot stopped'));
      },
    });
    engine.startGame().then(() => G.setTimeout(ready, 8000), report);
  }
  G.__igBoot = () => {
    if (started || closed) return;
    if (godot) return bootGodot();
    const entry = G.require;
    if (assetRuntime && !jsonSourcesReady) {
      jsonSourcesReady = true;
      for (const [path, item] of defined) {
        if (typeof path === 'string' && path.length <= 160 && jsonPath.test(path) && typeof item.text === 'string')
          jsonSources.set(path, item.text);
      }
    }
    try {
      entry('/game.js');
    } catch (e) {
      report(e);
      closed = true;
      for (const controller of assetReads) controller.abort();
      assetReads.clear();
      packAssets.clear();
      jsonSources.clear();
      return;
    }
    started = true;
    epoch = performance.now();
    sampleAt = epoch;
    post({ t: 'started' });
    emit('show', launch.options);
    resized();
    step(performance.now());
    schedule();
  };
  G.require = requireFrom('');
  if (godot) port.warming = true;
  post({ t: 'hello' });
})(window);
