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
    return !document.hidden && location.pathname.startsWith('/school/classroom/');
  }

  function repaint() {
    if (!onMap()) return;
    for (const canvas of document.querySelectorAll(tiles)) {
      try { requestPaint(canvas); } catch { /* Incompatible site implementation. */ }
    }
  }

  // A canvas may also go blank without a contextrestored event. Bound recovery
  // time on an idle map without reading pixels or forcing continuous rendering.
  let timer;
  function sync() {
    clearInterval(timer);
    if (!onMap()) return;
    repaint();
    timer = setInterval(repaint, 5000);
  }
  document.addEventListener('visibilitychange', sync);
  document.addEventListener('contextrestored', repaint, true);
  document.addEventListener('scrollend', repaint, true);
  window.addEventListener('pageshow', sync);
  window.addEventListener('pagehide', () => clearInterval(timer));
  window.navigation?.addEventListener('currententrychange', sync);
  sync();
})();
