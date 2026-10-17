import assert from 'node:assert/strict';
import test from 'node:test';
import { restoreWindowBounds, type WindowWorkArea } from '../src/window-state';

const primary = { x: 0, y: 25, width: 1920, height: 1055 };
const restore = (value: unknown, areas: WindowWorkArea[] = [primary], main = primary) => restoreWindowBounds(value, areas, main);

test('missing or corrupt persisted state restores centered defaults without throwing', () => {
  const expected = { x: 350, y: 123, width: 1220, height: 860, maximized: false };
  for (const value of [undefined, null, false, [], 'corrupt JSON', {}, { x: 10, y: 20 },
    { x: '10', y: 20, width: 900, height: 700 }, { x: NaN, y: 20, width: 900, height: 700 },
    { x: 10, y: Infinity, width: 900, height: 700 }, { x: 10, y: 20, width: 0, height: 700 },
    { x: 10, y: 20, width: 900, height: -1 }, { x: 10, y: 20, width: 900, height: '700' }]) {
    assert.deepEqual(restore(value), expected);
  }
});

test('normal bounds remain on their current display, including negative coordinates', () => {
  const left = { x: -1600, y: -100, width: 1600, height: 1000 };
  const saved = { x: -1450, y: -50, width: 1000, height: 700, maximized: false };
  assert.deepEqual(restore(saved, [primary, left]), saved);
  const ordinary = { x: 100, y: 150, width: 1000, height: 700, maximized: false };
  assert.deepEqual(restore(ordinary), ordinary);
});

test('a disconnected monitor returns the saved normal size to the center of the primary display', () => {
  assert.deepEqual(restore({ x: 2200, y: 100, width: 1000, height: 700, maximized: true }),
    { x: 460, y: 203, width: 1000, height: 700, maximized: true });
  const negativePrimary = { x: -1920, y: 25, width: 1920, height: 1055 };
  assert.deepEqual(restore({ x: 2200, y: 100, width: 1000, height: 700 }, [negativePrimary], negativePrimary),
    { x: -1460, y: 203, width: 1000, height: 700, maximized: false });
});

test('partly visible and oversized windows are fitted entirely inside the display with most overlap', () => {
  const secondary = { x: 1920, y: 25, width: 1600, height: 900 };
  assert.deepEqual(restore({ x: 1800, y: -100, width: 2500, height: 1400 }, [primary, secondary]),
    { x: 1920, y: 25, width: 1600, height: 900, maximized: false });
  assert.deepEqual(restore({ x: 1850, y: 1000, width: 900, height: 700 }),
    { x: 1020, y: 380, width: 900, height: 700, maximized: false });
});

test('undersized saved bounds respect minimum dimensions without leaving the visible work area', () => {
  assert.deepEqual(restore({ x: 1800, y: 1000, width: 300, height: 200 }),
    { x: 1160, y: 480, width: 760, height: 600, maximized: false });
});

test('small displays fit the window even when smaller than the normal minimum size', () => {
  const small = { x: 40, y: 60, width: 640, height: 480 };
  assert.deepEqual(restore(undefined, [small], small), { ...small, maximized: false });
  assert.deepEqual(restore({ x: 50, y: 80, width: 1220, height: 860 }, [small], small), { ...small, maximized: false });
});

test('maximized state is explicit and normal bounds never inherit fullscreen state', () => {
  const normal = { x: 100, y: 150, width: 1000, height: 700 };
  assert.deepEqual(restore({ ...normal, maximized: true, fullscreen: true }), { ...normal, maximized: true });
  for (const maximized of [undefined, false, 'true', 1]) {
    assert.deepEqual(restore({ ...normal, maximized, fullscreen: true }), { ...normal, maximized: false });
  }
});

test('invalid display rectangles are ignored and an empty display list falls back safely', () => {
  const invalid = { x: 0, y: 0, width: 0, height: 0 };
  assert.deepEqual(restore(undefined, [invalid, primary]), restore(undefined));
  assert.deepEqual(restore(undefined, []), restore(undefined));
  assert.deepEqual(restore(undefined, [primary], invalid), restore(undefined));
});
