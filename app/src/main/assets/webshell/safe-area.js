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
  const [t, r, b, l] = px.map(n => n + 'px');
  const padding = [t, r, b, l].join(' ');
  const safeBox = `box-sizing: border-box !important; padding: ${padding} !important;`;

  // The grid can mount after the first commit. Switch from the boot fallback in CSS,
  // without watching React updates or matching generated class names.
  const supportsHas = CSS.supports('selector(:has(> *))');
  const overlay = '> [data-slot="root"] > * > [data-shell-overlay]';
  const frame = 'body > #root > [data-slot="root"] > :has(> [data-shell-overlay])';
  const sidebar = ':has(> [data-slot="sidebar"])';
  const layout = supportsHas ? `
    body > #root:not(:has(${overlay})) { ${safeBox} }
    /* Grid tracks use the content box. Absolute children can still cover the padding box. */
    ${frame} { ${safeBox} }
    ${frame} > [data-sidebar-mask] { inset: 0 !important; }
    ${frame} > [data-shell-leading] { margin-top: ${t}; margin-left: ${l}; }
    ${frame} > [data-shell-overlay] { inset: ${padding} !important; }
    ${frame} > ${sidebar} { box-sizing: border-box; padding: ${t} 0 ${b} ${l}; }
    /* A docked column is already inside the grid. Expand its paint without moving its contents. */
    ${frame}:not([data-sidebar-drawer]) > ${sidebar} { margin: -${t} 0 -${b} -${l}; }
  ` : `body > #root { ${safeBox} }`;
  const rules = [
    layout,
    ':root { --dsh-frame-overlay-top: ' + Math.max(px[0], px[2]) + 'px; }',
    // Leave the backdrop at inset: 0. Only the image preview's absolute close button needs clearance.
    `body > [role="dialog"][aria-modal="true"] > * > img + button[aria-label] {
      margin-top: ${t}; margin-right: ${r};
    }`,
    // APK upgrades retain older Bridge editors with an unstyled, intrinsic-width textarea.
    `:where([role="dialog"][aria-modal="true"]
      textarea[rows="16"][spellcheck="false"][autocorrect="off"][autocapitalize="off"]:not([cols]):not([style])) {
      box-sizing: border-box; width: 100%;
    }`,
    // The fullscreen right panel uses 100vw even when a cutout narrows the frame.
    left || right ? '#root [data-sidebar-right-panel="fullscreen"] { max-width: calc(100vw - ' +
      (px[1] + px[3]) + 'px); }' : '',
    '[' + marker + '] { box-sizing: border-box !important; }',
    ...sides.map((side, i) => '[' + marker + '~="' + side + '"] { padding-' +
      side + ': ' + px[i] + 'px !important; }')
  ].join('\n');
  if (style.textContent !== rules) style.textContent = rules;
  const grid = supportsHas && root.querySelector(':scope ' + overlay)?.parentElement;
  const content = grid || root;
  const css = getComputedStyle(content);
  const fits = style.sheet && css.boxSizing === 'border-box' &&
    sides.every((side, i) => Math.abs(parseFloat(css.getPropertyValue('padding-' + side)) - px[i]) < 0.1) &&
    Math.abs(content.offsetHeight - viewport.clientHeight) <= 1 &&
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
  // At fractional densities a fling can stop one physical pixel short of the
  // navigation's end. DSH's scroll-state query then keeps the nested list hidden
  // to touch. Let the browser clamp the last fraction, only after scrolling ends.
  function finishSidebarScroll({ target: port }) {
    if (!port.matches?.('[data-sidebar-scrollport]') || port.scrollTop <= 0) return;
    // scrollTop is fractional. The two integer height readings can add
    // another CSS pixel of rounding error to the one physical pixel.
    const tolerance = 1 + 1 / (window.devicePixelRatio || 1);
    if (port.scrollHeight - port.clientHeight - port.scrollTop > tolerance) return;
    const list = port.querySelector('[data-sidebar-list-area]');
    if (list && list.scrollHeight > list.clientHeight && getComputedStyle(list).overflowY === 'hidden') {
      port.scrollTop = port.scrollHeight;
    }
  }
  syncPanels();
  window.addEventListener('resize', resize);
  root.addEventListener('scrollend', finishSidebarScroll, true);
  style.disconnectPanels = () => {
    mounts.disconnect();
    sizes.disconnect();
    window.removeEventListener('resize', resize);
    root.removeEventListener('scrollend', finishSidebarScroll, true);
    for (const panel of panels) panel.removeAttribute(marker);
  };
  return true;
})
