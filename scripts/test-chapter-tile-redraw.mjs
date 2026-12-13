import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../app/src/main/assets/chapter-tile-redraw.js', import.meta.url), 'utf8');

function fixture(pathname = '/school/classroom/3/3') {
  const document = new EventTarget();
  const window = new EventTarget();
  window.top = window;
  window.navigation = new EventTarget();
  const location = { origin: 'https://beastacademy.com', pathname };
  const timers = new Set();
  const canvases = [];
  document.querySelectorAll = selector => {
    assert.equal(selector, '[class*="pathStoneButtonAnimated"] > canvas');
    return canvases;
  };
  function tile(overrides = {}) {
    const canvas = {};
    const rive = { canvas, loaded: true, destroyed: false, drawOptimization: 'drawOnChanged',
      _needsRedraw: false, ...overrides };
    canvas.__reactFiber$test = { return: { memoizedProps: { pathStone: {}, rive } } };
    canvases.push(canvas);
    return rive;
  }
  vm.runInNewContext(source, {
    window, document, location,
    setInterval(fn, delay) { assert.equal(delay, 5000); timers.add(fn); return fn; },
    clearInterval(fn) { timers.delete(fn); }
  });
  return { window, document, location, timers, tile };
}

test('static tiles can lose pixels silently while their animation loop runs', () => {
  const { timers, tile } = fixture();
  const tiles = Array.from({ length: 25 }, () => tile());
  const visible = tiles.map((_, i) => i >= 17);
  function frame() {
    tiles.forEach((rive, i) => {
      if (rive._needsRedraw) visible[i] = true;
      rive._needsRedraw = false;
    });
  }
  frame();
  assert.equal(visible.filter(Boolean).length, 8);
  for (const tick of timers) tick();
  frame();
  assert.ok(visible.every(Boolean));
});

test('only compatible owners are asked to paint', () => {
  const { document, tile } = fixture();
  const others = [{ canvas: {} }, { loaded: false }, { destroyed: true },
    { drawOptimization: 'alwaysDraw' }, { _needsRedraw: undefined }].map(tile);
  const current = tile();
  document.dispatchEvent(new Event('contextrestored'));
  assert.equal(current._needsRedraw, true);
  assert.ok(others.every(r => !r._needsRedraw));
});

test('same-document navigation, visibility and page cache keep at most one timer', () => {
  const { document, window, location, tile, timers } = fixture('/school');
  const rive = tile();
  assert.equal(timers.size, 0);
  location.pathname = '/school/classroom/3/3';
  window.navigation.dispatchEvent(new Event('currententrychange'));
  assert.equal(timers.size, 1);
  document.hidden = true;
  document.dispatchEvent(new Event('visibilitychange'));
  assert.equal(timers.size, 0);
  rive._needsRedraw = false;
  document.dispatchEvent(new Event('scrollend'));
  assert.equal(rive._needsRedraw, false);
  document.hidden = false;
  document.dispatchEvent(new Event('visibilitychange'));
  assert.equal(rive._needsRedraw, true);
  window.dispatchEvent(new Event('pageshow'));
  assert.equal(timers.size, 1);
  window.dispatchEvent(new Event('pagehide'));
  assert.equal(timers.size, 0);
  window.dispatchEvent(new Event('pageshow'));
  location.pathname = '/school';
  window.navigation.dispatchEvent(new Event('currententrychange'));
  assert.equal(timers.size, 0);
});
