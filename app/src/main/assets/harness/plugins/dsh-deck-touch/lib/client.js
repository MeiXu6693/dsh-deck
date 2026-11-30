/**
 * dsh-deck-touch — Deck WebShell 的前端导航路由。
 *
 * 原生 EdgeGestureHost 只识别"横向滑动"，具体做什么全部由这里决定：
 *   swipe("right") = 下一个 tab → 页面返回 → 左侧栏
 *   swipe("left")  = 上一个 tab → 右侧栏
 *   back()        = 页面返回 → 关侧栏（DeckShell.back）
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
  const PLUGIN_VERSION = '0.1.0';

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

  /** 设置页把分区渲染成 nav 按钮，不是 role=tab。 */
  function visibleSettingsTabs() {
    const containers = document.querySelectorAll('[data-shortcut-modal="settings"], [role="dialog"]');
    let best = null;
    for (let i = 0; i < containers.length; i += 1) {
      const container = containers[i];
      if (!isVisible(container)) continue;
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

  /** 可见的页面级返回入口（插件详情返回、设置子页返回、弹窗返回）。 */
  function pageBackButton() {
    const nodes = document.querySelectorAll('[data-page-back], button[aria-label], [role="button"][aria-label], a[aria-label]');
    let best = null;
    for (let i = 0; i < nodes.length; i += 1) {
      const node = nodes[i];
      const label = (node.getAttribute('aria-label') || '').trim();
      const isBack = node.hasAttribute('data-page-back') || /^(返回|Back)/i.test(label);
      if (!isBack || !isVisible(node) || insideSidebar(node)) continue;
      const top = node.getBoundingClientRect().top;
      if (best === null || top < best.top) best = { node, top };
    }
    return best === null ? null : best.node;
  }

  function clickPageBack() {
    const button = pageBackButton();
    if (button === null) return false;
    button.click();
    return true;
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
      const group = visibleTabs();
      if (group !== null) {
        const index = activeTabIndex(group.tabs);
        const next = direction === 'right' ? index + 1 : index - 1;
        if (next >= 0 && next < group.tabs.length) {
          group.tabs[next].click();
          return 'handled';
        }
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
