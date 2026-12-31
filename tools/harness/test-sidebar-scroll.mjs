import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import vm from 'node:vm'

const source = await readFile(new URL('../../app/src/main/assets/webshell/safe-area.js', import.meta.url), 'utf8')

function shell(devicePixelRatio = 2.8125) {
  const handlers = new Set()
  const root = {
    clientHeight: 853, offsetHeight: 853, scrollHeight: 853,
    addEventListener(type, listener, capture) {
      assert.equal(type, 'scrollend')
      assert.equal(capture, true)
      handlers.add(listener)
    },
    removeEventListener(type, listener, capture) {
      if (type === 'scrollend' && capture) handlers.delete(listener)
    },
  }
  const style = { sheet: {}, remove() {} }
  const document = {
    querySelector: selector => selector === 'body > #root' ? root : style,
    head: {}, body: { children: [root] }, documentElement: { clientHeight: 853 },
  }
  class Observer { observe() {} disconnect() {} }
  const apply = vm.runInNewContext(source, {
    document, CSS: { supports: () => false }, ResizeObserver: Observer, MutationObserver: Observer,
    window: { devicePixelRatio, ResizeObserver: Observer, addEventListener() {}, removeEventListener() {} },
    getComputedStyle: element => element === root
      ? { boxSizing: 'border-box', getPropertyValue: () => '0px' } : element,
  })
  return { apply: () => apply(0, 0, 0, 0), handlers, root }
}

function sidebar({ scrollTop = 151.822, inside = true, overflowY = 'hidden', height = 2736 } = {}) {
  const list = { overflowY, scrollHeight: height, clientHeight: 576 }
  const writes = []
  const port = {
    scrollHeight: 764, clientHeight: 612,
    matches: selector => inside && selector === '[data-sidebar-scrollport]',
    querySelector: selector => selector === '[data-sidebar-list-area]' ? list : null,
    get scrollTop() { return scrollTop },
    set scrollTop(value) { writes.push(value) },
  }
  return { port, writes }
}

test('a fractional stop unlocks the next native swipe without handling touch events', () => {
  const { apply, handlers } = shell()
  assert.equal(apply(), true)
  assert.equal(apply(), true)
  assert.equal(handlers.size, 1)
  const { port, writes } = sidebar()
  for (const handler of handlers) handler({ target: port })
  assert.deepEqual(writes, [port.scrollHeight])
})

test('rounded height readings allow one physical pixel of travel, scaled with density', () => {
  for (const [density, scrollTop, finish] of [
    [2.625, 150.85714721679688, true], // Chrome reports 152 for a 151.188 CSS px navigation
    [2.625, 150.6, false],
    [1.5, 150.6666717529297, true],
    [3.5, 150.6666717529297, false],
  ]) {
    const { apply, handlers } = shell(density)
    assert.equal(apply(), true)
    const { port, writes } = sidebar({ scrollTop })
    for (const handler of handlers) handler({ target: port })
    assert.deepEqual(writes, finish ? [port.scrollHeight] : [])
  }
})

test('partial swipes, already scrollable lists and other surfaces keep their positions', () => {
  const { apply, handlers, root } = shell()
  assert.equal(apply(), true)
  for (const options of [{ scrollTop: 0 }, { scrollTop: 140 }, { inside: false },
    { overflowY: 'auto' }, { height: 576 }]) {
    const { port, writes } = sidebar(options)
    for (const handler of handlers) handler({ target: port })
    assert.deepEqual(writes, [])
  }
  root.scrollHeight += 40
  assert.equal(apply(), false)
  assert.equal(handlers.size, 0)
})
