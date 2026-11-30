/**
 * deck-shell.js — WebShell 注入脚本(WebShellActivity 在 document-start 注入)。
 *
 * 只在本机回环页面生效:http://127.0.0.1:<port>。别的来源一律不定义任何东西,
 * 也不去碰原生桥。原生桥(DeckShellBridge)只有四个白名单方法,没有通用调用入口:
 *   openSidebar() / closeSidebar() / openJobs() / openSystemSettings()
 *
 * 页面侧 API(window.DeckShell):
 *   openSidebar()         打开网页自己的侧栏(由页面实现,原生不代劳)
 *   closeSidebar()        关掉网页自己的侧栏
 *   openJobs()            请原生打开快捷面板;返回是否调到了原生桥
 *   openSystemSettings()  请原生打开 Deck 的应用设置页
 *   version               版本号,便于页面判断注入是否成功
 *
 * 侧栏的接入约定(三选一,按顺序尝试):
 *   1. window.deckShellHost = { openSidebar: function () {...}, closeSidebar: function () {...} }
 *   2. 监听 CustomEvent:deck-shell:open-sidebar / deck-shell:close-sidebar,并调用 event.preventDefault()
 *   3. 都不接时返回 false,原生侧会显示顶部兜底条,不会静默回到旧界面
 *
 * 原生 QuickPanel 的四项动作会以 CustomEvent(deck-shell:action, detail.action) 交给页面:
 * schedules / running / notifications。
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

  function openJobs() {
    return nativeCall("openJobs");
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

  var APP_SETTINGS_LABEL = "APP 设置";
  var APP_SETTINGS_ACTIVE_CLASS = "";

  function deckAppSettingsRow(title, desc, value) {
    return '<div style="display:flex;align-items:center;gap:8px;padding:16px 0;border-bottom:0.5px solid var(--dsw-alias-border-l2);">' +
      '<div style="flex:1;min-width:0;display:flex;flex-direction:column;gap:4px;">' +
        '<div style="font-size:14px;line-height:22px;color:var(--dsw-alias-label-primary);">' + title + '</div>' +
        (desc ? '<div style="font-size:12px;line-height:18px;color:var(--dsw-alias-label-tertiary);">' + desc + '</div>' : '') +
      '</div>' +
      '<div style="flex:none;font-size:14px;line-height:22px;color:var(--dsw-alias-label-secondary);">' + value + '</div>' +
    '</div>';
  }

  function deckAppSettingsGroup(title, rows) {
    return '<div style="font-size:14px;font-weight:500;line-height:22px;color:var(--dsw-alias-label-primary);padding:20px 0 2px;">' + title + '</div>' + rows.join("");
  }

  function deckAppSettingsPage() {
    var page = document.createElement("div");
    page.setAttribute("data-dsh-deck-bridge", "true");
    page.style.cssText = "display:none;flex-direction:column;width:100%;";
    page.innerHTML =
      '<div style="font-size:16px;font-weight:500;line-height:24px;color:var(--dsw-alias-label-primary);padding:8px 0 4px;">APP 设置</div>' +
      deckAppSettingsGroup("连接", [
        deckAppSettingsRow("DSH 连接", "本机 WebShell host", "运行中"),
        deckAppSettingsRow("手机连接", "USB / 无线 ADB、内置 shell", "查看"),
        deckAppSettingsRow("Shizuku", "授权、服务状态", "检查"),
      ]) +
      deckAppSettingsGroup("权限", [
        deckAppSettingsRow("麦克风", "语音输入与通话", "检查"),
        deckAppSettingsRow("相机", "拍照与扫码", "检查"),
        deckAppSettingsRow("通知", "常驻保活与任务提醒", "检查"),
        deckAppSettingsRow("悬浮窗", "画中画与悬浮面板", "检查"),
        deckAppSettingsRow("无障碍", "屏幕读取与自动操作", "检查"),
        deckAppSettingsRow("通知使用权", "读取通知内容", "检查"),
      ]) +
      deckAppSettingsGroup("能力", [
        deckAppSettingsRow("画中画", "离开 Deck 后悬浮查看任务", "已保留"),
        deckAppSettingsRow("Teach", "演示一次生成技能", "已保留"),
        deckAppSettingsRow("自动归档会话", "最多 20 个 / 7 天，可配置", "开启"),
      ]) +
      deckAppSettingsGroup("会话", [
        deckAppSettingsRow("当前会话", "自动归档只影响显示归档状态", "—"),
        deckAppSettingsRow("显示全部", "包含已归档会话", "查看"),
      ]) +
      deckAppSettingsGroup("诊断与关于", [
        deckAppSettingsRow("Host", "端口与运行状态", "运行中"),
        deckAppSettingsRow("版本", "Deck / DSH runtime", "—"),
      ]);
    return page;
  }

  function hideDeckAppSettings() {
    var state = window.__deckAppSettingsState;
    if (!state) return;
    for (var i = 0; i < state.hidden.length; i++) state.hidden[i][0].style.display = state.hidden[i][1];
    state.hidden = [];
    state.page.style.display = "none";
    state.button.classList.remove(state.activeClass);
    state.button.removeAttribute("aria-current");
  }

  function showDeckAppSettings() {
    var state = window.__deckAppSettingsState;
    if (!state) return;
    state.hidden = [];
    for (var i = 0; i < state.options.children.length; i++) {
      var child = state.options.children[i];
      if (child === state.page) continue;
      state.hidden.push([child, child.style.display]);
      child.style.display = "none";
    }
    state.page.style.display = "flex";
    state.button.classList.add(state.activeClass);
    state.button.setAttribute("aria-current", "true");
  }

  function installDeckAppSettings() {
    // APP 设置已由 DSH client 插件 (dsh-deck-bridge) 注册，保留空实现避免旧注入重复。
    return;
    var dialog = document.querySelector('[data-shortcut-modal="settings"]');
    if (!dialog) return;
    if (dialog.querySelector("[data-deck-app-nav]")) return;
    var first = dialog.querySelector("nav button");
    if (!first || !first.parentElement) return;
    var state = window.__deckAppSettingsState;
    if (state && state.dialog === dialog) return;
    var active = dialog.querySelector('nav button[aria-current="true"]') || first;
    var activeClass = "";
    for (var i = 0; i < active.classList.length; i++) {
      if (/active/i.test(active.classList[i])) { activeClass = active.classList[i]; break; }
    }
    if (!activeClass) activeClass = String(active.className).split(" ").filter(function (c) { return /active/i.test(c); }).pop() || "";
    var button = first.cloneNode(true);
    button.setAttribute("data-deck-app-nav", "true");
    button.removeAttribute("aria-current");
    button.removeAttribute("data-modal-autofocus");
    button.setAttribute("aria-label", APP_SETTINGS_LABEL);
    if (activeClass) button.classList.remove(activeClass);
    var label = button.querySelector('[class*="navLabel"]');
    if (label) label.textContent = APP_SETTINGS_LABEL;
    var use = button.querySelector("svg use");
    if (use) use.setAttribute("href", "#dsw-icon-settings-outline-medium");
    button.addEventListener("click", function (event) {
      event.preventDefault();
      event.stopPropagation();
      showDeckAppSettings();
    });
    first.parentElement.insertBefore(button, first);
    var options = dialog.querySelector('[class*="options"]');
    if (!options) return;
    var page = deckAppSettingsPage();
    options.appendChild(page);
    window.__deckAppSettingsState = { dialog: dialog, button: button, page: page, options: options, hidden: [], activeClass: activeClass };
    if (!window.__deckAppSettingsWired) {
      window.__deckAppSettingsWired = true;
      dialog.addEventListener("click", function (event) {
        var target = event.target;
        if (!target || !target.closest) return;
        if (target.closest("[data-deck-app-nav]")) return;
        hideDeckAppSettings();
      }, true);
    }
  }

  setInterval(installDeckAppSettings, 800);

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
    openJobs: openJobs,
    openSystemSettings: openSystemSettings
  });

  try {
    var existing = window.DeckShell;
    if (existing && typeof existing === "object") {
      ["openSidebar", "closeSidebar", "openJobs", "openSystemSettings"].forEach(function (name) {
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
