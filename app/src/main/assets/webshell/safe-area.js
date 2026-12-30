// Called by ShellInsets after a DSH document commits, and when its window insets change.
(function (top, right, bottom, left) {
  const root = document.querySelector('body > #root');
  const viewport = document.documentElement;
  let style = document.querySelector('style[data-deck-insets]');
  style?.disconnectPanels?.();
  if (!root || !document.head || !window.ResizeObserver) {
    style?.remove();
    return false;
  }
  if (!style) {
    style = document.createElement('style');
    style.setAttribute('data-deck-insets', '');
    document.head.appendChild(style);
  }

  const px = [top, right, bottom, left].map(n => n / (window.devicePixelRatio || 1));
  const sides = ['top', 'right', 'bottom', 'left'];
  const marker = 'data-deck-safe-edges';
  const rules = [
    'body > #root { box-sizing: border-box !important; padding: ' + px.map(n => n + 'px').join(' ') + ' !important; }',
    ':root { --dsh-frame-overlay-top: ' + Math.max(px[0], px[2]) + 'px; }',
    // Absolute preview controls use the frame clearance, independently of normal-flow padding.
    'body > :not(#root) { --dsh-frame-chrome-top: ' + px[0] + 'px; }',
    // The fullscreen right panel uses 100vw even when a cutout narrows the frame.
    left || right ? '#root [data-sidebar-right-panel="fullscreen"] { max-width: calc(100vw - ' +
      (px[1] + px[3]) + 'px); }' : '',
    '[' + marker + '] { box-sizing: border-box !important; }',
    ...sides.map((side, i) => '[' + marker + '~="' + side + '"] { padding-' +
      side + ': ' + px[i] + 'px !important; }')
  ].join('\n');
  if (style.textContent !== rules) style.textContent = rules;
  const css = getComputedStyle(root);
  const fits = style.sheet && css.boxSizing === 'border-box' &&
    sides.every((side, i) => Math.abs(parseFloat(css.getPropertyValue('padding-' + side)) - px[i]) < 0.1) &&
    Math.abs(root.offsetHeight - viewport.clientHeight) <= 1 &&
    root.scrollHeight <= root.clientHeight + 1;
  if (!fits) {
    style.remove();
    return false;
  }

  // A portal can switch between a centered card and a full-screen grid without remounting.
  // Measure the author's layout, not the padding applied on the previous pass.
  function fitPanel(panel) {
    panel.removeAttribute(marker);
    if (Math.abs(panel.offsetHeight - viewport.clientHeight) > 1 ||
        Math.abs(panel.offsetWidth - viewport.clientWidth) > 1) return;
    const computed = getComputedStyle(panel);
    const missing = sides.filter((side, i) => {
      const padding = parseFloat(computed.getPropertyValue('padding-' + side));
      return padding + 0.1 < px[i];
    });
    if (missing.length) panel.setAttribute(marker, missing.join(' '));
  }

  // Observe portal mounts and border sizes only. Changes in the main conversation never trigger a scan.
  const selector = 'dialog, [role="dialog"], [role="alertdialog"], [aria-modal="true"], main, [role="main"]';
  const panels = new Set();
  const sizes = new ResizeObserver(entries => {
    for (const entry of entries) {
      if (panels.has(entry.target)) fitPanel(entry.target);
    }
  });
  const mounts = new MutationObserver(syncPanels);
  function syncPanels() {
    mounts.disconnect();
    mounts.observe(document.body, { childList: true });
    const next = new Set();
    for (const layer of document.body.children) {
      if (layer === root) continue;
      if (layer.matches(selector)) next.add(layer);
      else {
        mounts.observe(layer, { childList: true });
        for (const panel of layer.querySelectorAll(selector)) next.add(panel);
      }
    }
    for (const panel of panels) {
      if (next.has(panel)) continue;
      sizes.unobserve(panel);
      panel.removeAttribute(marker);
      panels.delete(panel);
    }
    for (const panel of next) {
      if (panels.has(panel)) continue;
      panels.add(panel);
      sizes.observe(panel, { box: 'border-box' });
    }
  }
  function resize() {
    for (const panel of panels) fitPanel(panel);
  }
  syncPanels();
  window.addEventListener('resize', resize);
  style.disconnectPanels = () => {
    mounts.disconnect();
    sizes.disconnect();
    window.removeEventListener('resize', resize);
    for (const panel of panels) panel.removeAttribute(marker);
  };
  return true;
})
