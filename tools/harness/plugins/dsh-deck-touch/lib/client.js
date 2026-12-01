/**
 * dsh-deck-touch — Deck WebShell 的前端导航路由。
 *
 * 原生 EdgeGestureHost 只识别"横向滑动"，具体做什么全部由这里决定：
 *   swipe("right") = 左边的 tab → 页面返回 → 左侧栏
 *   swipe("left")  = 右边的 tab → 右侧栏
 *   back()        = 关设置 → 页面返回 → 关侧栏（DeckShell.back）
 *
 * 设置页是例外：只切设置分区，切到两端就停；系统返回优先关设置，绝不退回桌面。
 *
 * 对外契约 window.DeckShellNav 保持 v1（原生只读 version/ready/swipe/back）：
 *   handled = 做了动作；none = 没有可做的（原生静默）；error = 意外异常（原生提示重载）。
 * 探测、决策、执行三段分开写，任何 DOM 查询失败都不允许冒泡成页面错误。
 *
 * 横向拖动的"领取"（scrubber / slider / 横向滚动容器）在 document-start 的
 * deck-shell.js 里完成，不在本插件；本插件只处理已经确认要导航的手势。
 */
window.__ModuleLoader__.load({id:`dsh-deck-touch`,factory:require=>{
  const inject = [];

  const CONTRACT_VERSION = '1';
  const PLUGIN_VERSION = '0.1.1';

  // ---- probe：只读 DOM ----

  function isVisible(el) {
    if (!el) return false;
    try {
      const style = window.getComputedStyle(el);
      const rect = el.getBoundingClientRect();
      return !!el.offsetParent && style.display !== 'none' && style.visibility !== 'hidden' &&
        rect.width > 0 && rect.height > 0;
    } catch (error) {
      return false;
    }
  }

  function insideSidebar(node) {
    let current = node;
    while (current && current !== document.body) {
      if (current.hasAttribute &&
        (current.hasAttribute('data-sidebar') || current.hasAttribute('data-sidebar-panel') ||
          current.tagName === 'ASIDE')) return true;
      current = current.parentElement;
    }
    return false;
  }

  /** 最靠上的可见 tab 组：ARIA tabs 优先，设置弹窗的 nav 兜底。 */
  function visibleTabs() {
    const lists = document.querySelectorAll('[role="tablist"]');
    let best = null;
    for (let i = 0; i < lists.length; i += 1) {
      const list = lists[i];
      if (!isVisible(list) || insideSidebar(list)) continue;
      // 对话页的 对话/轨迹 是页面切换，不参与左右滑切 tab。
      if (list.hasAttribute('data-conversation-tabs') ||
        (typeof list.closest === 'function' && list.closest('[data-conversation-tabs]') !== null)) continue;
      const tabs = Array.prototype.filter.call(list.querySelectorAll('[role="tab"]'), isVisible);
      if (tabs.length < 2) continue;
      const top = list.getBoundingClientRect().top;
      if (best === null || top < best.top) best = { tabs, top };
    }
    if (best !== null) return best;
    return visibleSettingsTabs();
  }

  /** 这个容器里有没有一组可切的设置分区（至少 2 个可见按钮）。 */
  function hasSettingsNav(node) {
    const navs = node.querySelectorAll('nav');
    for (let j = 0; j < navs.length; j += 1) {
      if (!isVisible(navs[j])) continue;
      const tabs = Array.prototype.filter.call(
        navs[j].querySelectorAll('button, [role="tab"], [role="button"], a'),
        isVisible,
      );
      if (tabs.length >= 2) return true;
    }
    return false;
  }

  /**
   * 设置页的根。优先认 data-shortcut-modal="settings" 这个精确标记：
   * 设置打开时侧栏 dialog 也在 DOM 里（aria-label=导航），先扫 role=dialog 会把它误当成设置。
   */
  function settingsRoot() {
    const marked = document.querySelectorAll('[data-shortcut-modal="settings"]');
    for (let i = 0; i < marked.length; i += 1) {
      if (isVisible(marked[i])) return marked[i];
    }
    const nodes = document.querySelectorAll('[role="dialog"]');
    for (let i = 0; i < nodes.length; i += 1) {
      const node = nodes[i];
      if (!isVisible(node) || insideSidebar(node)) continue;
      const label = (node.getAttribute('aria-label') || '').trim();
      if (label === '导航' || /^nav(igation)?$/i.test(label)) continue;
      if (hasSettingsNav(node)) return node;
    }
    return null;
  }

  /** 设置页把分区渲染成 nav 按钮，不是 role=tab。 */
  function visibleSettingsTabs() {
    const container = settingsRoot();
    if (container === null) return null;
    let best = null;
    const navs = container.querySelectorAll('nav');
    for (let j = 0; j < navs.length; j += 1) {
      const nav = navs[j];
      if (!isVisible(nav)) continue;
      const tabs = Array.prototype.filter.call(
        nav.querySelectorAll('button, [role="tab"], [role="button"], a'),
        isVisible,
      );
      if (tabs.length < 2) continue;
      const top = nav.getBoundingClientRect().top;
      if (best === null || top < best.top) best = { tabs, top };
    }
    return best;
  }

  function activeTabIndex(tabs) {
    for (let i = 0; i < tabs.length; i += 1) {
      if (tabs[i].getAttribute('aria-selected') === 'true') return i;
      const current = tabs[i].getAttribute('aria-current');
      if (current !== null && current !== 'false') return i;
      if (tabs[i].getAttribute('aria-pressed') === 'true') return i;
      if (tabs[i].getAttribute('data-active') === 'true') return i;
      const classes = String(tabs[i].className || '');
      if (/(^|[ _-])(active|selected|current)([ _-]|$)/i.test(classes)) return i;
    }
    return 0;
  }

  /** tab 最近的滚动祖先：窄屏设置页是顶部横向条，宽屏是竖排 rail；没有就返回 null。 */
  function scrollContainer(node) {
    let current = node ? node.parentElement : null;
    while (current && current.nodeType === 1 && current !== document.body) {
      try {
        const style = window.getComputedStyle(current);
        const overflowX = String(style.overflowX || 'visible').trim();
        const overflowY = String(style.overflowY || 'visible').trim();
        const scrollsX = (overflowX === 'auto' || overflowX === 'scroll') &&
          current.scrollWidth > current.clientWidth + 1;
        const scrollsY = (overflowY === 'auto' || overflowY === 'scroll') &&
          current.scrollHeight > current.clientHeight + 1;
        if (scrollsX || scrollsY) return current;
      } catch (error) {
        // 样式读不到就继续往上找，不能因为一次查询失败决定滚谁。
      }
      current = current.parentElement;
    }
    return null;
  }

  function prefersReducedMotion() {
    try {
      return typeof window.matchMedia === 'function' &&
        window.matchMedia('(prefers-reduced-motion: reduce)').matches === true;
    } catch (error) {
      return false;
    }
  }

  /**
   * 把刚选中的 tab 放进它所在 tab 条的可视区。
   * 程序化 click() 不会移动焦点，DSH 的 onFocus 滚动因此不触发，窄屏设置页
   * 就会停在旧位置、把新选中的分区标题甩到屏幕外。
   * 已经完整可见时不动（避免每切一次都居中跳动）；block 用 nearest，
   * 内容列不是 tab 的祖先，所以不会被带着滚。
   */
  function revealTab(tab) {
    const scroller = scrollContainer(tab);
    if (scroller === null) return false;
    const seen = scroller.getBoundingClientRect();
    const rect = tab.getBoundingClientRect();
    const inside = rect.left >= seen.left && rect.right <= seen.right &&
      rect.top >= seen.top && rect.bottom <= seen.bottom;
    if (inside) return false;
    // 页面不可见时浏览器不会推进平滑滚动（后台 WebView/PiP），退回瞬时滚动。
    const instant = document.hidden === true || prefersReducedMotion();
    const options = {
      block: 'nearest',
      inline: 'center',
      behavior: instant ? 'auto' : 'smooth',
    };
    try {
      tab.scrollIntoView(options);
    } catch (error) {
      // 老 WebView 不认 options 对象或没有这个方法：宁可不动，也不能抛出去。
      try {
        tab.scrollIntoView();
      } catch (fallback) {
        return false;
      }
    }
    return true;
  }

  /**
   * 可见的页面级返回入口（插件详情返回、设置子页返回、弹窗返回）。
   * [root] 用来限制搜索范围：设置页打开时只找设置面板里的返回，避免点到背后会话的按钮。
   */
  function pageBackButton(root) {
    const scope = root && typeof root.querySelectorAll === 'function' ? root : document;
    const nodes = scope.querySelectorAll('[data-page-back], button[aria-label], [role="button"][aria-label], a[aria-label]');
    let best = null;
    for (let i = 0; i < nodes.length; i += 1) {
      const node = nodes[i];
      const label = (node.getAttribute('aria-label') || '').trim();
      const isBack = node.hasAttribute('data-page-back') || /^(返回|Back)/i.test(label);
      if (!isBack || !isVisible(node) || insideSidebar(node)) continue;
      // 插件卡片的标题按钮也能带 aria-label，别把它当返回。
      if (node.hasAttribute('aria-expanded') || node.hasAttribute('data-plugin-entry')) continue;
      if (node.getAttribute('role') === 'tab') continue;
      const top = node.getBoundingClientRect().top;
      if (best === null || top < best.top) best = { node, top };
    }
    return best === null ? null : best.node;
  }

  function clickPageBack(root) {
    const button = pageBackButton(root);
    if (button === null) return false;
    button.click();
    return true;
  }

  /**
   * 设置页里的关闭控件。
   * 先找 data 标记和 class 含 close 的按钮；aria-label 只接受“以关闭/close 开头”，
   * 避免把 “... command-feedback ...”（feedback 里有 back）当成返回/关闭。
   */
  function closeSettings(root) {
    const direct = root.querySelector('[data-dismiss], [data-modal-close]');
    if (isVisible(direct)) {
      direct.click();
      return true;
    }
    const buttons = root.querySelectorAll('button, [role="button"]');
    let candidate = null;
    for (let i = 0; i < buttons.length; i += 1) {
      const node = buttons[i];
      if (!isVisible(node)) continue;
      // 可展开的插件卡片、标签页不是关闭按钮。
      if (node.hasAttribute('aria-expanded') || node.hasAttribute('data-plugin-entry')) continue;
      if (node.getAttribute('role') === 'tab') continue;
      const classes = String(node.className || '');
      if (candidate === null && /(^|[ _-])close([ _-]|$)/i.test(classes)) {
        candidate = node;
        continue;
      }
      const label = (node.getAttribute('aria-label') || '').trim();
      if (candidate === null && /^(关闭|close|dismiss|返回|back)(\s|$|[：:,，])/i.test(label)) {
        candidate = node;
      }
    }
    if (candidate === null) return false;
    candidate.click();
    return true;
  }

  /** 设置弹窗一般监听 Escape；找不到关闭按钮时用它兜底。 */
  function pressEscape() {
    try {
      document.dispatchEvent(new KeyboardEvent('keydown', {
        key: 'Escape', code: 'Escape', bubbles: true, cancelable: true,
      }));
      return true;
    } catch (error) {
      return false;
    }
  }

  // ---- bridge：只碰 window.DeckShell，返回值统一归一 ----

  /** 调用 deck-shell.js 暴露的能力；返回契约见 bridgeStatus。 */
  function callShell(name) {
    const api = window.DeckShell;
    if (!api || typeof api[name] !== 'function') return 'unavailable';
    try {
      return api[name]();
    } catch (error) {
      return 'error';
    }
  }

  function bridgeStatus(result) {
    if (result === 'ok' || result === 'handled') return 'handled';
    if (result === 'missing' || result === 'none' || result === 'unavailable') return 'none';
    return 'error';
  }

  // ---- act：唯一的副作用段 ----

  function swipe(direction) {
    try {
      const settings = settingsRoot();
      const group = settings !== null ? visibleSettingsTabs() : visibleTabs();
      if (group !== null) {
        const index = activeTabIndex(group.tabs);
        // 右滑去左边的 tab，左滑去右边的 tab。
        const next = direction === 'right' ? index - 1 : index + 1;
        if (next >= 0 && next < group.tabs.length) {
          const target = group.tabs[next];
          target.click();
          try {
            revealTab(target);
          } catch (error) {
            // 分区已经切过去了；露出来只是锦上添花，不能影响 handled 契约。
          }
          return 'handled';
        }
        // 设置页没有侧栏/页面返回入口，切到头就停住。
        if (settings !== null) return 'none';
      } else if (settings !== null) {
        // 设置页刚打开、nav 还没渲染出来时也不要碰后台会话的 tab 或侧栏。
        return 'none';
      }
      if (direction === 'right') {
        if (clickPageBack()) return 'handled';
        return bridgeStatus(callShell('openLeftSidebar'));
      }
      return bridgeStatus(callShell('openRightSidebar'));
    } catch (error) {
      return 'error';
    }
  }

  function back() {
    try {
      const settings = settingsRoot();
      if (settings !== null) {
        if (clickPageBack(settings)) return 'handled';
        if (closeSettings(settings)) return 'handled';
        pressEscape();
        // 设置页还开着就不把 Activity 退回桌面；交给 DSH 的 Escape 处理。
        return 'handled';
      }
      if (clickPageBack()) return 'handled';
      return bridgeStatus(callShell('back'));
    } catch (error) {
      return 'error';
    }
  }

  // ---- install：幂等；已存在完整契约就保留，半安装则替换 ----

  function installNavigation() {
    const existing = window.DeckShellNav;
    if (existing && typeof existing.swipe === 'function' && typeof existing.back === 'function') {
      if (existing.version !== CONTRACT_VERSION && window.console && window.console.error) {
        window.console.error('dsh-deck-touch: DeckShellNav version ' + existing.version + ' already installed');
      }
      return;
    }
    try {
      Object.defineProperty(window, 'DeckShellNav', {
        value: Object.freeze({
          version: CONTRACT_VERSION,
          ready: true,
          swipe,
          back
        }),
        configurable: true,
        writable: false,
        enumerable: false
      });
      Object.defineProperty(window, 'DeckDeckTouch', {
        value: Object.freeze({
          plugin: 'dsh-deck-touch',
          version: PLUGIN_VERSION,
          contract: CONTRACT_VERSION
        }),
        configurable: true,
        writable: false,
        enumerable: false
      });
    } catch (error) {
      if (window.console && window.console.error) window.console.error('dsh-deck-touch navigation', error);
    }
  }

  function apply() {
    installNavigation();
  }

  // 模块一加载就安装，满足原生 verifyNavigationPlugin 的早期探测。
  installNavigation();

  return { apply, inject };
}});
