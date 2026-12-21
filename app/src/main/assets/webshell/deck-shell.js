// Installed by WebShell for one host. Cross-origin frames may see the raw
// Android interface but never receive the proof required by its methods.
(function (origin, key) {
  "use strict";
  if (window.top !== window || window.location.origin !== origin) return;
  if (window.DeckNative && !window.DeckShellBridge) {
    const native = window.DeckNative;
    const bridge = Object.create(null);
    for (const method of Object.keys(native)) {
      if (typeof native[method] !== "function") continue;
      bridge[method] = (...args) => native[method](key, ...args);
    }
    Object.defineProperty(window, "DeckShellBridge", { value: Object.freeze(bridge) });
  }

  // DSH's custom upload transport avoids WebView's blob worker lifetime issue.
  try {
    if (window.__DSH_FILE_UPLOAD__ === undefined && typeof window.fetch === "function") {
      Object.defineProperty(window, "__DSH_FILE_UPLOAD__", {
        value: Object.freeze({
          fetch: async function (path, init) {
            var target = new URL(path, document.baseURI);
            if (target.origin !== window.location.origin) throw new Error("Unexpected DSH upload origin");
            return window.fetch(target.href, Object.assign({}, init, { credentials: "same-origin", redirect: "error" }));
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
})
