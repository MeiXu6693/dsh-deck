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
  // Only the selected DSH document can opt into missing layout features.
  const missing = new Set(viewport.dataset?.deckLayout?.split(' '));
  const menus = [
    missing.has('menu') && '[data-menu-material][data-anchor-side]:not([data-context-menu])',
    missing.has('picker') && '[data-menu-material][data-model-menu]',
  ].filter(Boolean).join(', ');
  const settings = '[role="dialog"][data-shortcut-modal="settings"]';
  const modelRow = settings + ' [data-row-key] > div';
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
    menus ? `[data-deck-menu] {
      inset: var(--deck-menu-y) auto auto var(--deck-menu-x) !important;
      margin: 0 !important;
    }` : '',
    missing.has('menuHeight') ? `
      [data-deck-menu] { max-height: calc(100vh - 12px - var(--dsh-frame-overlay-top, 12px)); }
      [data-deck-menu][data-model-menu] { max-height: min(360px, calc(100vh - 96px)); }
    ` : '',
    // DSH ships its narrow settings grid under (width <= 767px). Keep the
    // desktop layout above that breakpoint, even after a rotation.
    missing.has('settings') ? `@media (max-width: 767px) {
      ${settings} {
        grid-template: auto auto minmax(0, 1fr) / minmax(0, 1fr) auto;
        width: 100%; max-width: none; height: 100%; border-radius: 0;
      }
      ${settings} > div:first-child { grid-area: 1 / 1; padding: 22px 0 0 16px; }
      ${settings} > nav { grid-area: 2 / 1 / 3 / -1; padding: 0; }
      ${settings} > nav > div {
        flex-direction: row; padding: 12px 16px 14px; overflow: auto hidden; overscroll-behavior: none;
      }
      ${settings} > nav > div > button {
        flex: 1 0 auto; justify-content: center; min-width: 108px; padding: 0 14px;
      }
      ${settings} > nav + div { grid-area: 1 / 2; height: auto; padding: 20px 16px 0 10px; }
      ${settings} > div:last-child { grid-area: 3 / 1 / 4 / -1; padding: 0 16px 24px; }
    }` : '',
    // Inherit the parent's tracks where subgrid is unavailable. Keep specificity
    // below the host's container queries on engines which already support them.
    missing.has('modelGrid') ? `
      :where(${modelRow}) { grid-template-columns: inherit; }
      :where(${modelRow}[data-expanded] > div:last-child) {
        grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 6px;
      }
    ` : '',
    // A 440px model row leaves 84px for the phone panel or 360px with the nav rail.
    missing.has('modelRow') ? `@media (max-width: 524px), (min-width: 768px) and (max-width: 800px) {
      ${modelRow} { grid-template-columns: minmax(0, 1fr) 28px 28px; }
      ${modelRow} > div:first-child { grid-column: 1; }
      ${modelRow} > div:first-child > span + span { display: none; }
      ${modelRow} > label + label { grid-area: 2 / 1 / 3 / -1; padding-top: 6px; }
      ${modelRow} > label + label > span:first-child { display: block; }
      ${modelRow}[data-expanded] > div:last-child {
        grid-column: 1 / -1; grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 8px;
      }
    }` : '',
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
    const edges = sides.filter((side, i) => {
      const padding = parseFloat(computed.getPropertyValue('padding-' + side));
      return padding + 0.1 < px[i];
    });
    if (edges.length) panel.setAttribute(marker, edges.join(' '));
  }

  // DSH portals keep their trigger identity even when CSS drops anchor().
  // Only move a menu with a matching open trigger. Keep DSH's content and sizing.
  const anchored = new Map();
  function menuTrigger(menu) {
    const name = menu.style.positionAnchor;
    for (const button of document.querySelectorAll('[aria-haspopup="menu"][aria-expanded="true"]')) {
      if (menu.id && button.getAttribute('aria-controls') === menu.id) return button;
      if (name && button.parentElement?.style.anchorName === name) return button;
    }
  }
  function placeMenu(menu, trigger) {
    if (!trigger.isConnected) return;
    const box = trigger.getBoundingClientRect();
    if (!box.width || !box.height) return;
    const model = menu.hasAttribute('data-model-menu');
    const gap = model ? 8 : 4;
    const w = menu.offsetWidth, h = menu.offsetHeight;
    const minX = Math.max(12, px[3]), minY = Math.max(12, px[0], px[2]);
    const maxX = viewport.clientWidth - Math.max(12, px[1]) - w;
    const maxY = viewport.clientHeight - Math.max(12, px[2]) - h;
    let x = model || menu.dataset.anchorAlign === 'end' ? box.right - w : box.left;
    const above = box.top - gap - h, below = box.bottom + gap;
    const preferTop = model || menu.dataset.anchorSide === 'top';
    const fitsAbove = above >= minY, fitsBelow = below <= maxY;
    const useTop = preferTop ? fitsAbove || !fitsBelow : !fitsBelow && fitsAbove;
    let y = useTop ? above : below;
    if (menu.dataset.anchorSide === 'right') {
      x = box.right + gap <= maxX ? box.right + gap : box.left - gap - w;
      y = box.top;
    }
    menu.style.setProperty('--deck-menu-x', Math.max(minX, Math.min(x, maxX)) + 'px');
    menu.style.setProperty('--deck-menu-y', Math.max(minY, Math.min(y, maxY)) + 'px');
    if (!menu.hasAttribute('data-deck-menu')) menu.setAttribute('data-deck-menu', '');
  }
  function moveMenus(event) {
    // Scrolling inside a long list of models does not move its trigger.
    for (const [menu, trigger] of anchored) {
      if (!event || event.target === window || event.target.contains?.(trigger)) placeMenu(menu, trigger);
    }
  }
  function releaseMenu(menu) {
    if (!anchored.delete(menu)) return;
    menu.removeAttribute('data-deck-menu');
    menu.style.removeProperty('--deck-menu-x');
    menu.style.removeProperty('--deck-menu-y');
    if (!anchored.size) window.removeEventListener('scroll', moveMenus, true);
  }

  // Observe portal mounts and border sizes only. Changes in the main conversation never trigger a scan.
  const selector = 'dialog, [role="dialog"], [role="alertdialog"], [aria-modal="true"], main, [role="main"]' +
    (menus ? ', ' + menus : '');
  const panels = new Set();
  const sizes = new ResizeObserver(entries => {
    for (const entry of entries) {
      if (anchored.has(entry.target)) placeMenu(entry.target, anchored.get(entry.target));
      else if (panels.has(entry.target)) fitPanel(entry.target);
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
      releaseMenu(panel);
      panel.removeAttribute(marker);
      panels.delete(panel);
    }
    for (const panel of next) {
      if (panels.has(panel)) continue;
      if (menus && panel.matches(menus)) {
        const trigger = menuTrigger(panel);
        if (!trigger) continue;
        anchored.set(panel, trigger);
        placeMenu(panel, trigger);
        window.addEventListener('scroll', moveMenus, true);
      }
      panels.add(panel);
      sizes.observe(panel, { box: 'border-box' });
    }
  }
  function resize() {
    for (const panel of panels) if (!anchored.has(panel)) fitPanel(panel);
    moveMenus();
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
    for (const menu of anchored.keys()) releaseMenu(menu);
    for (const panel of panels) panel.removeAttribute(marker);
  };
  return true;
})
