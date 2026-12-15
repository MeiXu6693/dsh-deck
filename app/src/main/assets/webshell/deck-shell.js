/**
 * deck-shell.js — WebShell 注入脚本（WebShellActivity 在 document-start 注入）。
 *
 * 只做一件事：DSH 文件上传的自定义传输。
 * Android WebView 会在 blob URL 的 Worker 启动前丢掉它，所以用页面自己的 fetch
 * 完整走一遍上传；这是 DSH 支持的传输钩子，与导航无关。
 *
 * 页面导航（滑动切 tab、返回、开关侧栏）全部由 DSH 客户端插件 dsh-deck-touch 负责；
 * 横向拖动的归属（滑杆、时间轴、横向滚动容器）也由插件在 pointerdown 时通过
 * DeckShellBridge.captureHorizontal 上报。本脚本不再暴露 window.DeckShell，
 * 不再做回环判断，也不再监听指针事件。
 */
(function () {
  "use strict";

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
})();
