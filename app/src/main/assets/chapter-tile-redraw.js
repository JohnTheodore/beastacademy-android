// Rive can keep advancing a static path stone after its canvas loses its pixels.
// Request one paint on the existing animation loop, without resizing or replaying.
(() => {
  'use strict';
  if (window !== window.top || location.origin !== 'https://beastacademy.com') return;

  const tiles = '[class*="pathStoneButtonAnimated"] > canvas';
  function requestPaint(canvas) {
    // Beast Academy v12.154.0 exposes the owning Rive instance in React props.
    // Decline unfamiliar component trees, replaced instances and render modes.
    const key = Object.keys(canvas).find(k => k.startsWith('__reactFiber$'));
    if (!key) return;
    let fiber = canvas[key];
    for (let depth = 0; fiber && depth < 12; depth++, fiber = fiber.return) {
      const props = fiber.memoizedProps;
      if (!props?.pathStone) continue;
      const rive = props.rive;
      if (rive?.canvas === canvas && rive.loaded && !rive.destroyed &&
          rive.drawOptimization === 'drawOnChanged' && rive._needsRedraw === false) {
        rive._needsRedraw = true;
      }
      return;
    }
  }

  function onMap() {
    return !document.hidden && /^\/school\/classroom(?:\/\d+(?:\/\d+)?)?\/?$/.test(location.pathname);
  }

  function repaint() {
    if (!onMap()) return;
    for (const canvas of document.querySelectorAll(tiles)) {
      const {top, right, bottom, left} = canvas.getBoundingClientRect();
      if (bottom <= 0 || right <= 0 || top >= window.innerHeight || left >= window.innerWidth) continue;
      try { requestPaint(canvas); } catch { /* Incompatible site implementation. */ }
    }
  }

  // A canvas may also go blank without a contextrestored event. Bound recovery
  // time on an idle map without reading pixels or forcing continuous rendering.
  let timer, route;
  function stop() {
    clearInterval(timer);
    timer = undefined;
  }
  function sync() {
    if (!onMap()) return stop();
    if (timer !== undefined && route === location.pathname) return;
    stop();
    route = location.pathname;
    repaint();
    timer = setInterval(repaint, 5000);
  }
  document.addEventListener('visibilitychange', sync);
  document.addEventListener('contextrestored', repaint, true);
  document.addEventListener('scrollend', repaint, true);
  window.addEventListener('pageshow', sync);
  window.addEventListener('pagehide', stop);
  if (window.navigation) {
    window.navigation.addEventListener('currententrychange', sync);
  } else {
    window.addEventListener('popstate', sync);
    for (const method of ['pushState', 'replaceState']) {
      const original = history[method];
      history[method] = function(...args) {
        const oldPath = location.pathname;
        const result = Reflect.apply(original, this, args);
        if (location.pathname !== oldPath) sync();
        return result;
      };
    }
  }
  sync();
})();
