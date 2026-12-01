/**
 * deck-shell.js — WebShell 注入脚本(WebShellActivity 在 document-start 注入)。
 *
 * 只在本机回环页面生效:http://127.0.0.1:<port>。别的来源一律不定义任何东西,
 * 也不去碰原生桥。原生桥只暴露白名单方法,没有通用调用入口;这里用到:
 *   openSidebar() / closeSidebar() / openSystemSettings()
 *
 * 页面侧 API(window.DeckShell):
 *   openSidebar()         打开网页自己的侧栏(由页面实现,原生不代劳)
 *   closeSidebar()        关掉网页自己的侧栏
 *   openSystemSettings()  请原生打开 Deck 的应用设置页
 *   version               版本号,便于页面判断注入是否成功
 *
 * 侧栏的接入约定(三选一,按顺序尝试):
 *   1. window.deckShellHost = { openSidebar: function () {...}, closeSidebar: function () {...} }
 *   2. 监听 CustomEvent:deck-shell:open-sidebar / deck-shell:close-sidebar,并调用 event.preventDefault()
 *   3. 都不接时返回 false,原生侧会显示顶部兜底条,不会静默回到旧界面
 *
 */
(function () {
  "use strict";

  var location = window.location;
  var expectedPort = window.__DECK_SHELL_PORT__;
  var loopback = location.protocol === "http:" && location.hostname === "127.0.0.1" &&
    (expectedPort ? location.port === String(expectedPort) : location.port !== "");

  if (!loopback) return;

  // DSH file-upload has a supported custom transport hook. Android WebView can
  // drop a blob-URL Worker before it starts, so use the page's authenticated
  // fetch for the whole upload instead of the Worker path.
  try {
    if (window.__DSH_FILE_UPLOAD__ === undefined && typeof window.fetch === "function") {
      Object.defineProperty(window, "__DSH_FILE_UPLOAD__", {
        value: Object.freeze({
          fetch: function (path, init) {
            var target = new URL(path, document.baseURI).href;
            return window.fetch(target, Object.assign({ credentials: "include" }, init || {}));
          }
        }),
        configurable: true,
        writable: false,
        enumerable: false
      });
    }
  } catch (error) {
    if (window.console && window.console.error) window.console.error("deck-shell upload transport", error);
  }

  // DSH-owned horizontal surfaces (timeline scrubber, range slider, horizontal
  // scroller) declare it through touch-action/ARIA. A pointerdown there claims the
  // upcoming swipe for the page, so the native host must not turn it into navigation.
  var HORIZONTAL_TARGETS = 'input[type="range"], [role="slider"], [data-horizontal-drag]';

  function capturesHorizontal(target) {
    var node = target;
    while (node && node.nodeType === 1) {
      try {
        if (node.matches && node.matches(HORIZONTAL_TARGETS)) return true;
        var style = window.getComputedStyle(node);
        var action = String(style.touchAction || "auto").trim();
        if (action === "none" || action === "pan-x" || action === "pan-x pan-y") return true;
        var overflowX = String(style.overflowX || "visible").trim();
        if ((overflowX === "auto" || overflowX === "scroll") && node.scrollWidth > node.clientWidth + 1) return true;
      } catch (error) {
        // Keep walking; a style lookup failure must not decide the gesture.
      }
      node = node.parentElement;
    }
    return false;
  }

  function reportHorizontalCapture(target) {
    var bridge = window.DeckShellBridge;
    if (!bridge || typeof bridge.captureHorizontal !== "function") return;
    try {
      bridge.captureHorizontal(capturesHorizontal(target));
    } catch (error) {
      // A bridge that cannot answer leaves the native gesture in charge.
    }
  }

  window.addEventListener("pointerdown", function (event) {
    if (event && event.isPrimary === false) return;
    reportHorizontalCapture(event && event.target ? event.target : document.body);
  }, { capture: true, passive: true });

  function nativeCall(name) {
    try {
      var bridge = window.DeckShellBridge;
      if (!bridge || typeof bridge[name] !== "function") return false;
      // 用对象调用,别把方法摘出来:Java 注入的方法依赖 this。
      bridge[name]();
      return true;
    } catch (error) {
      return false;
    }
  }

  function hostAdapter(name) {
    var host = window.deckShellHost;
    if (!host || typeof host !== "object") return null;
    var fn = host[name];
    return typeof fn === "function" ? fn : null;
  }

  function dispatch(name) {
    try {
      var event = new CustomEvent(name, { cancelable: true, detail: { source: "deck-shell" } });
      return window.dispatchEvent(event) === false;
    } catch (error) {
      return false;
    }
  }

  // DSH Web already renders a sidebar toggle. Bridge the native edge gesture to it
  // without asking the page to implement a second sidebar.
  function clickAria(label) {
    var button = document.querySelector('button[aria-label="' + label + '"]');
    if (!button) return false;
    button.click();
    return true;
  }

  // DSH 的 aria-label 会随界面语言和展开状态变化（打开侧边栏 / 收起侧边栏 / Open sidebar /
  // Collapse sidebar），拿它当选择器时：侧栏已展开、或者界面不是中文，就一定找不到按钮，
  // 手势于是被误报成「侧栏没有响应」。data-sidebar-opener / data-sidebar-toggle 是 DSH 自己
  // 用于焦点归位的稳定契约（0.2.3-alpha.2 与 alpha.3 都有），优先用它。
  function isOpenLabel(label) {
    return /打开|展开|open/i.test(label);
  }

  function openSidebar() {
    var hostOpen = hostAdapter("openSidebar");
    if (hostOpen) {
      try { return hostOpen.call(window.deckShellHost) !== false; } catch (error) { return false; }
    }
    var opener = document.querySelector("[data-sidebar-opener]");
    if (opener) { opener.click(); return true; }
    var toggle = document.querySelector("[data-sidebar-toggle]");
    if (toggle) {
      // toggle 的 aria-label 是「这个按钮会做什么」：写着打开=当前收起，写着收起=当前展开。
      // 已展开时再点会把它收起来，所以不点，但手势意图已满足，返回 true（不能弹「没有响应」）。
      if (isOpenLabel(toggle.getAttribute("aria-label") || "")) toggle.click();
      return true;
    }
    if (clickAria("打开侧边栏")) return true;
    return dispatch("deck-shell:open-sidebar");
  }

  function closeSidebar() {
    var hostClose = hostAdapter("closeSidebar");
    if (hostClose) {
      try { return hostClose.call(window.deckShellHost) !== false; } catch (error) { /* fall through */ }
    }
    var toggle = document.querySelector("[data-sidebar-toggle]");
    if (toggle) {
      // 已展开才点（点它是收起）；已经收起就什么都不做，也不误报。
      if (!isOpenLabel(toggle.getAttribute("aria-label") || "")) toggle.click();
      return true;
    }
    if (clickAria("收起侧边栏")) return true;
    if (dispatch("deck-shell:close-sidebar")) return true;
    nativeCall("closeSidebar");
    return true;
  }

  function openSystemSettings() {
    return nativeCall("openSystemSettings");
  }

  // DSH renders its own left/right sidebars. These helpers only click the
  // page's own toggle buttons; Deck never draws a second sidebar.
  function visibleButtons() {
    return Array.prototype.filter.call(
      document.querySelectorAll('button[data-sidebar-toggle], button[data-sidebar-right-expand], button[aria-label*="侧边栏"]'),
      function (button) {
        var style = window.getComputedStyle(button);
        var rect = button.getBoundingClientRect();
        return !!button.offsetParent && style.display !== "none" && style.visibility !== "hidden" &&
          rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.left < window.innerWidth;
      }
    );
  }

  function sidebarButton(kind, open) {
    var buttons = visibleButtons();
    for (var i = 0; i < buttons.length; i++) {
      var button = buttons[i];
      var label = button.getAttribute("aria-label") || "";
      var isLeft = button.getAttribute("data-sidebar-toggle") === "true" || label.indexOf("边栏") >= 0 && label.indexOf("右侧") < 0;
      var isRight = button.getAttribute("data-sidebar-right-expand") === "true" || label.indexOf("右侧") >= 0;
      if (kind === "left" ? !isLeft : !isRight) continue;
      var isOpen = label.indexOf("收起") === 0;
      if (open ? !isOpen : isOpen) return button;
    }
    return null;
  }

  function clickSidebar(kind, open) {
    var button = sidebarButton(kind, open);
    if (!button) return false;
    button.click();
    return true;
  }

  function openLeftSidebar() {
    // An open right sidebar wins: close it; otherwise open the left one.
    if (clickSidebar("right", false)) return "ok";
    if (clickSidebar("left", true)) return "ok";
    return "missing";
  }

  function openRightSidebar() {
    // An open left sidebar wins: close it; otherwise open the right one.
    if (clickSidebar("left", false)) return "ok";
    if (clickSidebar("right", true)) return "ok";
    return "missing";
  }

  function back() {
    // Page-level navigation belongs to the dsh-deck-touch client plugin; this
    // bridge only closes the DSH sidebar the page itself renders.
    if (clickSidebar("right", false) || clickSidebar("left", false)) return "handled";
    return "none";
  }

  var api = Object.freeze({
    version: "1",
    openSidebar: openSidebar,
    closeSidebar: closeSidebar,
    openLeftSidebar: openLeftSidebar,
    openRightSidebar: openRightSidebar,
    back: back,
    openSystemSettings: openSystemSettings
  });

  try {
    var existing = window.DeckShell;
    if (existing && typeof existing === "object") {
      ["openSidebar", "closeSidebar", "openSystemSettings"].forEach(function (name) {
        if (typeof existing[name] !== "function") {
          Object.defineProperty(existing, name, {
            value: api[name], configurable: true, writable: false, enumerable: true
          });
        }
      });
      if (!existing.version) {
        Object.defineProperty(existing, "version", { value: "1", configurable: true, enumerable: true });
      }
    } else {
      Object.defineProperty(window, "DeckShell", {
        value: api, configurable: true, writable: false, enumerable: false
      });
    }
    window.__deckShellReady = true;
  } catch (error) {
    window.__deckShellReady = false;
  }
})();
