// Installed by WebShell for one host. Cross-origin frames may see the raw
// Android interface but never receive the proof required by its methods.
(function (origin, key) {
  "use strict";
  if (window.top !== window || window.location.origin !== origin) return;

  // Android Use 0.6.17-dev.2 and .3 put the assistant in the phone card.
  // APK updates preserve installed plugins. Reuse the actual button and its
  // original click handler, only when the old layout is present.
  function settingsSnapshot(raw) {
    if (!raw?.includes('"assistant"') || !window.requestAnimationFrame ||
        document.querySelector('[data-deck-settings="app"][data-deck-layout="device"]')) return raw;
    window.requestAnimationFrame(() => {
      const page = document.querySelector('[data-deck-settings="app"]');
      if (!page || page.hasAttribute('data-deck-layout')) return;
      const cards = Array.from(page.querySelectorAll(':scope > [data-deck-group]'));
      const card = title => cards.find(group => group.querySelector('h3')?.textContent === title);
      const phone = card('手机操控');
      const background = card('通知与后台任务');
      if (!phone || !background) return;
      const groups = JSON.parse(raw).permissionGroups || [];
      const assistant = groups.flatMap(group => group.rows).find(item => item.key === 'assistant');
      if (!assistant) return;
      const button = Array.from(phone.querySelectorAll('button[data-deck-row]')).find(row =>
        row.getAttribute('aria-label') === [assistant.title, assistant.status].join('，'));
      const rows = background.querySelectorAll('button[data-deck-row]');
      if (!button || rows.length !== 2) return;
      rows[1].style.borderBottom = rows[0].style.borderBottom;
      button.style.borderBottom = 'none';
      rows[1].after(button);
    });
    return raw;
  }

  if (window.DeckNative && !window.DeckShellBridge) {
    const native = window.DeckNative;
    const bridge = Object.create(null);
    for (const method of Object.keys(native)) {
      if (method === "requestVoiceSetting" || method === "previewWakeReply" || typeof native[method] !== "function") continue;
      bridge[method] = (...args) => {
        const value = native[method](key, ...args);
        return method === "getAppSettings" ? settingsSnapshot(value) : value;
      };
    }
    // Keep the proof inside this document-start closure. An enable requires both the switch
    // and a separate trusted click on the matching DSH confirmation, in the same document.
    if (typeof native.requestVoiceSetting === "function") {
      const closest = Function.prototype.call.bind(Element.prototype.closest);
      const attr = Function.prototype.call.bind(Element.prototype.getAttribute);
      let pending = null, decision = null;
      const clear = () => { pending = null; decision = null; };
      window.addEventListener("click", event => {
        decision = null;
        if (!event.isTrusted || !(event.target instanceof Element) || document.hidden) return;
        const confirm = closest(event.target, "[data-deck-voice-confirm]");
        const row = closest(event.target, "[data-deck-setting]");
        const setting = row && attr(row, "data-deck-setting");
        if (confirm && pending && attr(confirm, "data-deck-voice-confirm") === pending &&
            closest(confirm, '[role="dialog"][aria-modal="true"]')) {
          decision = { event, setting: pending + ":on" };
        } else if (setting === "vendorWake:off" || setting === "lockedWake:off" || setting === "voiceAutoSubmit:off" ||
            setting === "wakeReply:off" || setting === "wakeReply:preview") {
          decision = { event, setting };
        }
        if (setting === "vendorWake:on" || setting === "lockedWake:on" || setting === "voiceAutoSubmit:on" ||
            setting === "wakeReply:on") pending = setting.split(":")[0];
        else if (confirm || closest(event.target, "button") ||
            !closest(event.target, '[role="dialog"][aria-modal="true"]')) pending = null;
      }, true);
      window.addEventListener("pagehide", clear);
      window.addEventListener("deck-update-background", clear);
      if (typeof native.previewWakeReply === "function") {
        bridge.previewWakeReply = () => {
          const click = decision;
          decision = null;
          if (!click || !click.event.eventPhase || document.hidden || click.setting !== "wakeReply:preview") return false;
          return native.previewWakeReply(key);
        };
      }
      bridge.requestVoiceSetting = (name, enabled) => {
        const click = decision;
        decision = null;
        if (!click || !click.event.eventPhase || document.hidden || typeof enabled !== "boolean" ||
            typeof name !== "string" || click.setting !== name + (enabled ? ":on" : ":off")) return false;
        return native.requestVoiceSetting(key, name, enabled);
      };
    }
    bridge.takeoverEvents = true;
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
  return settingsSnapshot;
})
