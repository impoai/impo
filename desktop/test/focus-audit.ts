/**
 * Focus and clipping audit for Web/Desktop (web/README.md, Visual audit). A hand tool, not a
 * gate: it visits every main route against the local fixture, presses Tab through every
 * focusable element with real key events, and reports each focus ring that an ancestor's
 * overflow cuts, each control whose own box is cut, and each sidebar item that still shows a
 * ring after a mouse click. Run before a Web or Desktop release:
 *
 *   IMPO_AUDIT_WIDTH=1280 npm run audit:focus --workspace desktop
 *
 * Environment: IMPO_DESKTOP_DEV_URL (Vite), IMPO_DESKTOP_API_ORIGIN (fixture),
 * IMPO_AUDIT_WIDTH (default 1280), IMPO_AUDIT_THEME (light | dark), IMPO_AUDIT_OUT (report dir),
 * IMPO_AUDIT_CAPTURE (a label whose ring is pictured, on IMPO_AUDIT_CAPTURE_ROUTE, default /feed).
 */
import { app, BrowserWindow, nativeTheme } from 'electron';
import { mkdtemp, mkdir, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

// macOS stops painting an occluded window; the audit needs focus and paint while other apps are in front.
app.commandLine.appendSwitch('disable-backgrounding-occluded-windows');
app.commandLine.appendSwitch('disable-renderer-backgrounding');
process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5241/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3141';
const width = Number(process.env.IMPO_AUDIT_WIDTH ?? 1280);
const theme = process.env.IMPO_AUDIT_THEME === 'dark' ? 'dark' : 'light';
const routes = ['/', '/feed', '/gadgets', '/rewind', '/tasks', '/triggers', '/about-you', '/connections', '/settings'];
const timeout = setTimeout(() => { console.error('audit timed out'); app.exit(1); }, 600_000);
app.on('window-all-closed', () => {});

/** Runs in the page: what the focused element's ring is, and what cuts it. */
const probe = String.raw`(() => {
  const el = document.activeElement;
  if (!el || el === document.body) return null;
  const describe = (node) => {
    const label = node.getAttribute('aria-label') || node.innerText?.trim().split('\n')[0] || node.getAttribute('placeholder') || node.getAttribute('data-testid') || '';
    return node.tagName.toLowerCase() + (node.id ? '#' + node.id : '') + (label ? ' "' + label.slice(0, 40) + '"' : '');
  };
  // The ring may be drawn by the element or by an ancestor through :has(:focus-visible).
  let ring = null;
  for (let node = el, depth = 0; node && depth < 10; node = node.parentElement, depth++) {
    const style = getComputedStyle(node);
    const w = parseFloat(style.outlineWidth) || 0;
    if (style.outlineStyle !== 'none' && w > 0) {
      const offset = parseFloat(style.outlineOffset) || 0, r = node.getBoundingClientRect(), grow = w + offset;
      ring = { by: describe(node), self: node === el, width: w, offset, rect: { left: r.left - grow, top: r.top - grow, right: r.right + grow, bottom: r.bottom + grow } };
      break;
    }
  }
  if (!ring) for (let node = el, depth = 0; node && depth < 4; node = node.parentElement, depth++) {
    // Fields draw their focus as an inset box-shadow on the field frame.
    const shadow = getComputedStyle(node).boxShadow;
    if (shadow && shadow !== 'none' && /0px 0px 0px (?!0px)[0-9.]+px/.test(shadow)) { ring = { by: describe(node) + ' (box-shadow)', self: node === el, width: 0, offset: 0, rect: null }; break; }
  }
  const box = el.getBoundingClientRect();
  if (box.width === 0 && box.height === 0) return null;
  const cut = (rect) => {
    let scrolledY = false;
    for (let node = el.parentElement; node && node !== document.documentElement; node = node.parentElement) {
      const style = getComputedStyle(node);
      if (style.overflowX === 'visible' && style.overflowY === 'visible' && style.clipPath === 'none') continue;
      const r = node.getBoundingClientRect();
      const clip = { left: r.left + node.clientLeft, top: r.top + node.clientTop, right: r.left + node.clientLeft + node.clientWidth, bottom: r.top + node.clientTop + node.clientHeight };
      // A scroller cuts only along the axis it does not scroll into view; the visible window is what counts.
      const sides = [];
      if (style.overflowX !== 'visible' && rect.left < clip.left - 0.5) sides.push('left');
      if (style.overflowX !== 'visible' && rect.right > clip.right + 0.5) sides.push('right');
      // Content below the fold of any vertical scroller is scrolled, not cut.
      const scrollsY = scrolledY || (/auto|scroll/.test(style.overflowY) && node.scrollHeight > node.clientHeight);
      if (/auto|scroll/.test(style.overflowY) && node.scrollHeight > node.clientHeight) scrolledY = true;
      if (style.overflowY !== 'visible' && !scrollsY && rect.top < clip.top - 0.5) sides.push('top');
      if (style.overflowY !== 'visible' && !scrollsY && rect.bottom > clip.bottom + 0.5) sides.push('bottom');
      if (sides.length) return { by: describe(node) + (node.className && typeof node.className === 'string' ? ' .' + node.className.trim().split(/\s+/).filter(c=>!/^x[0-9a-z]{5,}$/.test(c)).slice(0, 6).join('.') : ''), sides, overflow: style.overflowX + '/' + style.overflowY };
    }
    return null;
  };
  const looks = ring ? null : Array.from({ length: 6 }, (_, i) => { let n = el; for (let k = 0; k < i && n; k++) n = n.parentElement; if (!n) return null; const c = getComputedStyle(n); return { node: describe(n).slice(0, 30), outline: c.outlineStyle + ' ' + c.outlineWidth, shadow: c.boxShadow.slice(0, 80), border: c.borderColor }; });
  return { looks, element: describe(el), focusVisible: el.matches(':focus-visible'), ring, ringCut: ring?.rect ? cut(ring.rect) : null, boxCut: cut({ left: box.left, top: box.top, right: box.right, bottom: box.bottom }) };
})()`;

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-focus-audit-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  nativeTheme.themeSource = theme;
  require('../src/main');
  const output = resolve(process.env.IMPO_AUDIT_OUT ?? resolve(__dirname, '../../../../.local/focus-audit'));
  await mkdir(output, { recursive: true });
  let failed = false;
  try {
    await app.whenReady();
    let window: BrowserWindow | undefined;
    for (let i = 0; i < 200; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    if (!window) throw new Error('No window');
    // Keep painting and focus events alive while another app is in front.
    window.webContents.setBackgroundThrottling(false);
    window.showInactive();
    window.setMinimumSize(320, 400);
    window.setSize(width, 900);
    const page = window.webContents;
    const capture = async (file: string, rect?: Electron.Rectangle) => {
      try { await writeFile(join(output, file), (await page.capturePage(rect)).toPNG()); } catch (error) { console.error(`capture ${file}: ${error}`); }
    };
    const js = <T = unknown>(script: string): Promise<T> => page.executeJavaScript(script);
    const wait = async (script: string, what: string) => {
      for (let i = 0; i < 200; i++) { if (await js(script)) return; await delay(50); }
      throw new Error(`Did not reach: ${what}`);
    };
    const key = async (keyCode: string, modifiers: ('shift')[] = []) => {
      page.sendInputEvent({ type: 'keyDown', keyCode, modifiers });
      page.sendInputEvent({ type: 'keyUp', keyCode, modifiers });
      await delay(60);
    };
    const click = async (x: number, y: number) => {
      page.sendInputEvent({ type: 'mouseDown', x: Math.round(x), y: Math.round(y), button: 'left', clickCount: 1 });
      page.sendInputEvent({ type: 'mouseUp', x: Math.round(x), y: Math.round(y), button: 'left', clickCount: 1 });
      await delay(400);
    };
    // The one-time profile links sheet traps focus; dismiss it wherever it appears.
    const dismissPrompts = () => js('Array.from(document.querySelectorAll("button")).find(x=>x.checkVisibility()&&x.innerText.trim()==="Not now")?.click()');
    await wait('!!document.querySelector("textarea, [data-hold-bar]")', 'Main Chat');
    await delay(600);
    await dismissPrompts();

    type Hit = { element: string; focusVisible: boolean; ring: { by: string; self: boolean; width: number; offset: number } | null; ringCut: unknown; boxCut: unknown };
    const report: { route: string; kind: string; element: string; detail: unknown }[] = [];
    for (const route of routes) {
      await page.loadURL(new URL(route.slice(1), process.env.IMPO_DESKTOP_DEV_URL).toString());
      await wait('document.readyState === "complete" && !!document.querySelector("nav, .sidebar, main")', route);
      await delay(900);
      await dismissPrompts();
      await delay(200);
      // Start from the top of the document, whatever the page autofocused.
      await js('window.scrollTo(0,0); const b=document.body; b.tabIndex=-1; b.focus({preventScroll:true}); b.removeAttribute("tabindex")');
      const seen = new Set<string>();
      const stops: string[] = [];
      for (let step = 0; step < 200; step++) {
        await key('Tab');
        const hit = await js<Hit | null>(probe);
        if (!hit) continue;
        // Stop when Tab wraps back to the first stop; a repeat elsewhere is a roving widget.
        if (seen.has(hit.element)) { if (hit.element === seen.values().next().value) break; continue; }
        seen.add(hit.element);
        stops.push(hit.element);
        if (!hit.ring && hit.focusVisible) report.push({ route, kind: 'no-ring', element: hit.element, detail: (hit as Hit & { looks: unknown }).looks });
        if (hit.ringCut) report.push({ route, kind: 'ring-cut', element: hit.element, detail: { ring: hit.ring, cut: hit.ringCut } });
        if (hit.boxCut) report.push({ route, kind: 'box-cut', element: hit.element, detail: hit.boxCut });
        // IMPO_AUDIT_CAPTURE="Browser" also pictures the stops whose label matches, hit or not.
        const named = process.env.IMPO_AUDIT_CAPTURE && hit.element.includes(`"${process.env.IMPO_AUDIT_CAPTURE}"`) && route === (process.env.IMPO_AUDIT_CAPTURE_ROUTE ?? "/feed");
        if (hit.ringCut || hit.boxCut || named) {
          // A picture of each hit, with some room around it, for the report.
          const r = await js<{ x: number; y: number; width: number; height: number }>('(()=>{const r=document.activeElement.getBoundingClientRect();return {x:Math.max(0,Math.floor(r.left-40)),y:Math.max(0,Math.floor(r.top-30)),width:Math.ceil(r.width+80),height:Math.ceil(r.height+60)}})()');
          await capture(named ? `stop-${theme}-${width}-${process.env.IMPO_AUDIT_CAPTURE}.png` : `hit-${theme}-${width}-${report.length}.png`, r);
        }
      }
      console.log(`stops\t${route}\t${stops.length}`);
      if (!stops.length) {
        report.push({ route, kind: 'unreached', element: await js<string>('document.activeElement?.outerHTML.slice(0,120) ?? "none"'), detail: null });
        await capture(`unreached-${theme}-${width}-${route.replace(/\W/g, '') || 'chat'}.png`);
      }
    }
    // Mouse clicks run last: opening the Browser may move window focus. A mouse click on each
    // sidebar item must not leave a keyboard ring behind.
    {
      const route = '/';
      await page.loadURL(process.env.IMPO_DESKTOP_DEV_URL!);
      await wait('!!document.querySelector("textarea, [data-hold-bar]")', 'Main Chat');
      await delay(600);
      await dismissPrompts();
      const items = await js<{ x: number; y: number; label: string; href: string | null }[]>(
        'Array.from(document.querySelectorAll(".sidebar a, .sidebar button")).filter(x=>x.checkVisibility()).map(x=>{const r=x.getBoundingClientRect();return {x:r.left+r.width/2,y:r.top+r.height/2,label:(x.getAttribute("aria-label")||x.innerText).trim().split("\\n")[0],href:x.getAttribute("href")}})');
      for (const item of [...items.filter(x => x.href), ...items.filter(x => !x.href)]) {
        if (!item.href && item.label === 'Browser') {
          // A dialog closed with the mouse returns focus to its trigger; that must stay ringless.
          await click(item.x, item.y);
          try { await wait('!!document.querySelector("dialog[open], [role=dialog]")', 'the Browser dialog'); }
          catch { report.push({ route, kind: 'skipped', element: 'Browser dialog did not open', detail: null }); continue; }
          await delay(400);
          const close = await js<{ x: number; y: number } | null>('(()=>{const b=Array.from(document.querySelectorAll("dialog[open] button, [role=dialog] button")).find(x=>/close/i.test(x.getAttribute("aria-label")||x.innerText));if(!b)return null;const r=b.getBoundingClientRect();return {x:r.left+r.width/2,y:r.top+r.height/2}})()');
          if (close) {
            await click(close.x, close.y);
            const after = await js<Hit | null>(probe);
            if (after?.focusVisible && after.ring) report.push({ route, kind: 'ring-after-click', element: after.element + ' (dialog closed by mouse)', detail: after.ring });
          }
          continue;
        }
        if (!item.href) continue; // other buttons navigate; links cover the rule
        await click(item.x, item.y);
        const after = await js<Hit | null>(probe);
        if (after?.focusVisible && after.ring) report.push({ route, kind: 'ring-after-click', element: after.element, detail: after.ring });
        await page.loadURL(process.env.IMPO_DESKTOP_DEV_URL!);
        await wait('!!document.querySelector("textarea, [data-hold-bar]")', 'Main Chat again');
        await delay(500);
        await dismissPrompts();
      }
    }
    const counts = report.reduce<Record<string, number>>((all, row) => ({ ...all, [row.kind]: (all[row.kind] ?? 0) + 1 }), {});
    const name = `focus-audit-${width}-${theme}.json`;
    await writeFile(join(output, name), JSON.stringify({ width, theme, counts, report }, null, 2));
    console.log(JSON.stringify({ event: 'focus_audit', width, theme, counts, file: join(output, name) }));
    for (const row of report) console.log(`${row.kind}\t${row.route}\t${row.element}\t${JSON.stringify(row.detail)}`);
  } catch (error) {
    failed = true;
    console.error(error);
  } finally {
    clearTimeout(timeout);
    app.exit(failed ? 1 : 0);
  }
}

main().catch(error => { console.error(error); app.exit(1); });
