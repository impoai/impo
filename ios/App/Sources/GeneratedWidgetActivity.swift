// Kept equivalent to web/src/generated-widget-activity.ts and Android GeneratedWidgetActivity.
// Runs only inside this generated widget; no native bridge or global WebKit timer control.
enum GeneratedWidgetActivity {
    static let script = #"""
    (() => {
      const later = window.setTimeout.bind(window), cancel = window.clearTimeout.bind(window);
      const frame = window.requestAnimationFrame.bind(window), cancelFrame = window.cancelAnimationFrame.bind(window);
      const tasks = new Map(), animations = new Set();
      let active = false, next = 0;
      function schedule(id, task) {
        if (!active) return;
        task.due = Date.now() + task.remaining;
        const run = (time) => {
          task.native = undefined;
          if (!active || !tasks.has(id)) return;
          if (task.kind !== 'interval') tasks.delete(id);
          try { task.fn(...(task.kind === 'frame' ? [time] : task.args)); }
          finally { if (task.kind === 'interval' && tasks.has(id)) { task.remaining = task.delay; schedule(id, task); } }
        };
        task.native = task.kind === 'frame' ? frame(run) : later(run, task.remaining);
      }
      function add(kind, fn, delay, args) {
        if (typeof fn !== 'function') throw new TypeError('Widget timers require a function');
        const id = ++next, wait = Math.max(kind === 'interval' ? 1 : 0, Number(delay) || 0);
        const task = { kind, fn, args, delay: wait, remaining: wait };
        tasks.set(id, task); schedule(id, task); return id;
      }
      function remove(id) {
        const task = tasks.get(id);
        if (!task) return;
        (task.kind === 'frame' ? cancelFrame : cancel)(task.native); tasks.delete(id);
      }
      window.setTimeout = (fn, delay, ...args) => add('timeout', fn, delay, args);
      window.setInterval = (fn, delay, ...args) => add('interval', fn, delay, args);
      window.clearTimeout = window.clearInterval = window.cancelAnimationFrame = remove;
      window.requestAnimationFrame = (fn) => add('frame', fn, 0, []);
      function visibility(shown) {
        if (active === shown) return;
        active = shown;
        document.documentElement.toggleAttribute('data-impo-paused', !active);
        if (active) {
          for (const [id, task] of tasks) schedule(id, task);
          for (const animation of animations) animation.play();
          animations.clear();
        } else {
          for (const task of tasks.values()) {
            (task.kind === 'frame' ? cancelFrame : cancel)(task.native);
            task.native = undefined; task.remaining = Math.max(0, task.due - Date.now());
          }
          for (const animation of document.getAnimations()) if (animation.playState === 'running') { animations.add(animation); animation.pause(); }
        }
      }
      document.documentElement.setAttribute('data-impo-paused', '');
      window.addEventListener('message', (event) => {
        if (event.source === parent && event.data?.type === 'impo:widget-visibility' && typeof event.data.visible === 'boolean') visibility(event.data.visible);
      });
      parent.postMessage({ type: 'impo:widget-ready' }, '*');
    })();
    """#

    static let relay = #"""
    (() => {
      let visible = false;
      const send = () => document.querySelector('iframe')?.contentWindow?.postMessage({ type: 'impo:widget-visibility', visible }, '*');
      window.impoSetWidgetVisible = (value) => { visible = value === true; send(); };
      window.addEventListener('message', (event) => {
        if (event.source === parent && event.data?.type === 'impo:widget-visibility' && typeof event.data.visible === 'boolean') window.impoSetWidgetVisible(event.data.visible);
        else if (event.source === document.querySelector('iframe')?.contentWindow && event.data?.type === 'impo:widget-ready') send();
      });
    })();
    """#

    static let pausedStyle = "html[data-impo-paused] *,html[data-impo-paused] *::before,html[data-impo-paused] *::after{animation-play-state:paused!important}"
}
