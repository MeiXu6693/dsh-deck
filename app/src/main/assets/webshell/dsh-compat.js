// Run before the host's boot script, in the selected DSH document only.
(function (mount) {
  'use strict';
  const selected = () => window === window.top && (location.href === mount || location.href.startsWith(mount + '#'));
  if (!selected()) return;

  // Release-time opt-outs by method or layout name. No user settings.
  const disabled = new Set([]);
  const pending = [];

  function provide(target, key, value) {
    if (!disabled.has(key) && typeof target[key] === 'undefined') pending.push({ target, key, value });
  }

  // Synced config and the provider form clone plain data without transfers.
  // A detached PerformanceMark uses the native structured serializer and
  // does not publish the data on the performance timeline.
  if (typeof PerformanceMark === 'function' && 'detail' in PerformanceMark.prototype) {
    provide(window, 'structuredClone', function (value, options) {
      if (options?.transfer?.length) throw new DOMException('Cannot transfer objects', 'DataCloneError');
      if (value === undefined) return undefined;
      return new PerformanceMark('clone', { detail: value }).detail;
    });
  }

  // Both boot readiness and the model settings store create deferred promises.
  provide(Promise, 'withResolvers', function () {
    let resolve, reject;
    const promise = new this((yes, no) => { resolve = yes; reject = no; });
    return { promise, resolve, reject };
  });

  provide(AbortSignal.prototype, 'throwIfAborted', function () {
    if (!this.aborted) return;
    if (this.reason !== undefined) throw this.reason;
    throw new DOMException('The operation was aborted.', 'AbortError');
  });

  // The event stream joins the generation and request lifetimes. Abort once,
  // preserving the first reason and removing listeners from the other sources.
  provide(AbortSignal, 'any', function (signals) {
    const sources = [...signals];
    if (sources.some(source => !(source instanceof AbortSignal))) throw new TypeError('Expected AbortSignal');
    const controller = new AbortController();
    const first = sources.find(source => source.aborted);
    if (first) controller.abort(first.reason);
    else {
      const abort = event => controller.abort(event.target.reason);
      for (const source of sources) {
        source.addEventListener('abort', abort, { once: true, signal: controller.signal });
      }
    }
    return controller.signal;
  });

  // Settings and model pickers sort shared snapshots. Never mutate their input.
  provide(Array.prototype, 'toSorted', function (compare) {
    return Array.from(this).sort(compare);
  });

  // Running-session indicators and schedules read snapshots in reverse order.
  provide(Array.prototype, 'toReversed', function () {
    const length = Math.trunc(this.length);
    return Array.from({ length }, (_, i) => this[length - 1 - i]);
  });

  // The conversation view looks backwards through pending input and turns.
  for (const method of ['findLast', 'findLastIndex']) {
    provide(Array.prototype, method, function (test, context) {
      if (typeof test !== 'function') throw new TypeError('Expected a predicate');
      for (let i = this.length - 1; i >= 0; i--) {
        const item = this[i];
        if (test.call(context, item, i, this)) return method === 'findLast' ? item : i;
      }
      return method === 'findLast' ? undefined : -1;
    });
  }

  // Markdown uses the browser's URL parser to distinguish links from files.
  provide(URL, 'canParse', function (value, base) {
    try { new URL(value, base); return true; }
    catch { return false; }
  });

  // Older Chromium folds the provider into the path of a non-special URL.
  // DSH dispatches resources by hostname, then routes sidebar tabs by pathname.
  function opaqueResources() {
    if (disabled.has('resourceUrl')) return false;
    try {
      const sample = new URL('dsh-resource://probe/item');
      return sample.hostname === '' && sample.pathname === '//probe/item';
    } catch { return false; }
  }

  function splitResourcePaths() {
    const proto = URL.prototype;
    const host = Object.getOwnPropertyDescriptor(proto, 'hostname');
    const path = Object.getOwnPropertyDescriptor(proto, 'pathname');
    if (!host?.configurable || !path?.configurable || !host.get || !path.get) return;

    // Only DSH's simple provider names. Leave credentials, ports, other schemes
    // and the encoded path untouched. Keep the native constructor and setters.
    const provider = /^\/\/([a-z][a-z0-9-]*)\//i;
    Object.defineProperties(proto, {
      hostname: {
        get() {
          const value = host.get.call(this);
          if (value || this.protocol !== 'dsh-resource:') return value;
          return provider.exec(path.get.call(this))?.[1] || value;
        },
      },
      pathname: {
        get() {
          const value = path.get.call(this);
          if (!value.startsWith('//') || this.protocol !== 'dsh-resource:' || host.get.call(this)) return value;
          const name = provider.exec(value)?.[1];
          return name ? value.slice(2 + name.length) : value;
        },
      },
    });
  }

  // safe-area.js can reuse its portal observers for these missing capabilities.
  // Chromium gained anchor() and the position-area spelling in different releases.
  const layout = [
    !CSS.supports('top', 'anchor(top)') && 'menu',
    !CSS.supports('position-area', 'top span-left') && 'picker',
    !CSS.supports('height', '100dvh') && 'menuHeight',
    !matchMedia('(width >= 0px)').matches && 'settings',
    !CSS.supports('grid-template-columns', 'subgrid') && 'modelGrid',
    !CSS.supports('container-type', 'inline-size') && 'modelRow',
  ].filter(key => key && !disabled.has(key)).join(' ');
  if (!pending.length && !layout && !opaqueResources()) return;
  // A proxy can serve its sign-in form at the exact mount. Wait for the DSH
  // head marker, before the body settles boot readiness. Never read its value.
  function checkHead() {
    const dsh = Object.prototype.hasOwnProperty.call(window, '__DSH_BOOT__');
    if (!dsh) return !!document.body || document.readyState !== 'loading';
    if (!selected()) return true;
    if (layout && document.documentElement.dataset.deckLayout !== layout) {
      document.documentElement.dataset.deckLayout = layout;
    }
    for (const { target, key, value } of pending) {
      if (typeof target[key] === 'undefined') {
        Reflect.defineProperty(target, key, { value, writable: true, configurable: true });
      }
    }
    if (opaqueResources()) splitResourcePaths();
    return true;
  }
  if (!checkHead()) {
    const observer = new MutationObserver(() => {
      if (checkHead()) observer.disconnect();
    });
    observer.observe(document, { childList: true, subtree: true });
  }
})
