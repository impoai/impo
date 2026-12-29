'use strict';
(function (G) {
  const handler = G.webkit.messageHandlers.impoGameHost;
  const send = handler.postMessage.bind(handler);
  const port = {
    postMessage(text) {
      send(String(text));
    },
    onmessage: null,
    // Only runtime.js sees this object. The navigator loses it below, before any game script runs.
    mediaDevices: G.navigator.mediaDevices,
  };
  let host = false,
    hidden = document.visibilityState === 'hidden';
  const deliver = (message) => {
    if (typeof port.onmessage === 'function') port.onmessage({ data: JSON.stringify(message) });
  };
  Object.defineProperty(G, '__igHost', {
    value(text) {
      let message;
      try {
        message = JSON.parse(text);
      } catch {
        return;
      }
      if (message.t === 'pause') host = true;
      else if (message.t === 'resume') {
        host = false;
        if (hidden) return;
      }
      deliver(message);
    },
    writable: false,
    configurable: false,
  });
  document.addEventListener('visibilitychange', () => {
    hidden = document.visibilityState === 'hidden';
    if (hidden) deliver({ t: 'pause' });
    else if (!host) deliver({ t: 'resume' });
  });

  for (const name of ['AudioContext', 'webkitAudioContext']) {
    const Native = G[name];
    if (typeof Native !== 'function') continue;
    G[name] = class extends Native {
      constructor(options) {
        super(options);
        let announced = false;
        this.addEventListener('statechange', () => {
          const interrupted = this.state === 'interrupted';
          if (interrupted === announced || (interrupted && (hidden || host))) return;
          announced = interrupted;
          deliver({ t: 'audio', interrupted });
        });
      }
    };
  }

  const refuse = () => {
    throw new DOMException('Unavailable for catalog games', 'NotSupportedError');
  };
  const lock = (owner, name, setter) => {
    const found = owner && Object.getOwnPropertyDescriptor(owner, name);
    if (!found) return;
    try {
      Object.defineProperty(
        owner,
        name,
        setter
          ? { get: found.get, set: refuse, enumerable: found.enumerable, configurable: false }
          : { value: refuse, writable: false, enumerable: found.enumerable, configurable: false },
      );
    } catch {}
  };
  for (const [owner, name] of [
    [G.Element, 'innerHTML'],
    [G.Element, 'outerHTML'],
    [G.ShadowRoot, 'innerHTML'],
  ])
    lock(owner?.prototype, name, true);
  for (const [owner, name] of [
    [G.Element, 'insertAdjacentHTML'],
    [G.Element, 'setHTMLUnsafe'],
    [G.Element, 'setHTML'],
    [G.Element, 'attachShadow'],
    [G.ShadowRoot, 'setHTMLUnsafe'],
    [G.ShadowRoot, 'setHTML'],
    [G.Document, 'write'],
    [G.Document, 'writeln'],
    [G.Document, 'open'],
    [G.Document, 'execCommand'],
    [G.Range, 'createContextualFragment'],
    [G.Navigator, 'share'],
    [G.Navigator, 'canShare'],
    [G.Navigator, 'sendBeacon'],
  ])
    lock(owner?.prototype, name, false);
  lock(G.Document, 'parseHTMLUnsafe', false);
  lock(G.Document, 'parseHTML', false);
  for (const name of ['geolocation', 'clipboard', 'mediaDevices', 'credentials', 'locks', 'storage', 'contacts', 'xr'])
    try {
      Object.defineProperty(G.Navigator.prototype, name, { get: () => undefined, configurable: false });
    } catch {}
  for (const name of [
    'WebTransport',
    'BroadcastChannel',
    'PaymentRequest',
    'ApplePaySession',
    'Notification',
    'indexedDB',
    'caches',
    'openDatabase',
    'showOpenFilePicker',
    'showSaveFilePicker',
    'showDirectoryPicker',
  ])
    try {
      delete G[name];
      if (name in G) Object.defineProperty(G, name, { value: undefined, writable: false, configurable: false });
    } catch {}

  const surface = {
    margin: '0',
    padding: '0',
    width: '100%',
    height: '100%',
    overflow: 'hidden',
    background: 'transparent',
    'touch-action': 'none',
    '-webkit-user-select': 'none',
    'user-select': 'none',
    '-webkit-touch-callout': 'none',
    '-webkit-tap-highlight-color': 'transparent',
    'overscroll-behavior': 'none',
  };
  const canvas = { position: 'fixed', left: '0', top: '0', width: '100%', height: '100%', display: 'block', 'touch-action': 'none' };
  for (const [element, rules] of [
    [document.documentElement, surface],
    [document.body, surface],
    [document.getElementById('screen'), canvas],
  ])
    for (const [name, value] of Object.entries(rules)) element.style.setProperty(name, value);

  const source = Object.getOwnPropertyDescriptor(G.HTMLImageElement.prototype, 'src');
  Object.defineProperty(G.HTMLImageElement.prototype, 'src', {
    get: source.get,
    set(value) {
      if (!/^(data|blob|https):/i.test(String(value))) this.crossOrigin = 'anonymous';
      source.set.call(this, value);
    },
    enumerable: source.enumerable,
    configurable: true,
  });

  G.impoGameHost = port;
  lock(Object.getPrototypeOf(handler), 'postMessage', false);
  for (const hide of [
    () => delete G.webkit,
    () => (G.webkit = undefined),
    () => Object.defineProperty(G, 'webkit', { value: undefined, writable: false, configurable: false }),
  ])
    try {
      hide();
    } catch {}
})(window);
