// Nothing from a console message, URL, request body or exception is copied to
// the report. Match standard API names, including a few not yet shimmed by Deck.
export const methods = [
  'Promise.withResolvers', 'AbortSignal.any', 'AbortSignal.prototype.throwIfAborted',
  'Array.prototype.toSorted', 'Array.prototype.toReversed', 'Array.prototype.findLast',
  'Array.prototype.findLastIndex', 'URL.canParse', 'structuredClone',
  'Array.prototype.toSpliced', 'Array.prototype.with', 'Object.groupBy', 'Map.groupBy',
  'Array.fromAsync', 'Promise.try', 'URL.parse', 'AbortSignal.timeout', 'RegExp.escape',
  'String.prototype.toWellFormed', 'Set.prototype.union', 'Set.prototype.intersection',
]

export function fault(name, message) {
  if (name === 'SyntaxError' || /SyntaxError: Unexpected (token|identifier)/.test(message)) return 'SyntaxError'
  if (/is not (a function|defined)/.test(message)) {
    for (const method of methods) {
      const member = method.split('.prototype.')[1]
      const call = member ? '.' + member : method
      if (message.includes(call + ' is not ')) return method
    }
    return 'unknown-call'
  }
  if (name) return ['ReferenceError', 'TypeError', 'RangeError'].includes(name) ? name : 'pageerror'
}

export const stages = {
  connection: '连接', menu: '账号菜单', models: '模型设置', devices: '设备列表',
  history: '历史会话', picker: '模型菜单', preview: '文件预览', native: '原生保护',
}

const advice = {
  connection: '核对 __DSH_BOOT__ 时序、AbortSignal.any / throwIfAborted 和 Promise.withResolvers。检查会话列表和同一连接双向帧。',
  menu: '检查 anchor(top)、aria-controls 与 data-anchor-side。仅缺失且按钮匹配时启用 safe-area.js 的 menu 定位。',
  models: '检查 listProviders、Promise.withResolvers 和 toSorted。窄屏检查范围查询、subgrid 与容器查询，复核 settings / modelGrid / modelRow。',
  devices: '检查设备列表和配对请求的资源分派，核对 dsh-resource 的 hostname 与 pathname。',
  history: '检查会话投影、findLast / findLastIndex 和 Markdown 的 URL.canParse。',
  picker: '检查 position-area: top span-left 与 dvh。核对模型菜单按钮关联后复查 picker / menuHeight。',
  preview: '核对 dsh-resource://file/ 的 provider、编码路径和 workspaceFiles.read。仅旧解析形态可用 resourceUrl，不改其他协议。',
  native: '原生实现或布局被改动。先与未注入的 DSH 比较，再检查 dsh-compat.js 的 provide、resourceUrl 和布局能力检测。',
}

// A guard alone is not sufficient for a new polyfill. Name the semantics to
// exercise before considering a small local fallback, especially on old V8.
const review = {
  'Object.groupBy': '覆盖空原型、符号键与回调索引。',
  'Map.groupBy': '覆盖迭代器和对象键的引用相等性。',
  'Array.prototype.toSpliced': '覆盖负索引、稀疏数组和原数组不变。',
  'Array.prototype.with': '覆盖负索引、越界异常和原数组不变。',
  'URL.parse': '验证非法地址返回 null、相对路径与 base 的处理。',
  'AbortSignal.timeout': '核对超时原因、活动时间与取消后的资源释放。',
}

export function suggestions(row, control) {
  if (row.blocked) return ['检查临时 DSH、合成会话、Chromium 版本和 Linux 依赖。环境失败不计入兼容结论。']
  if (row.errors.includes('SyntaxError')) return [
    '解析失败。先排除响应格式错误，再检查发布物语法。脚本解析前无法用运行时补丁修复，需由 DSH 调整构建目标或升级内核。',
  ]
  const hints = []
  if (row.steps.connection === 'FAIL' && row.features?.online === false && !row.api?.['session/list']) {
    hints.push('浏览器报告离线。先核对本机 Web profile 的 connection.recovery.followBrowserNetwork 和回环服务。')
  }
  const shared = Object.keys(stages).filter(stage => row.steps[stage] === 'FAIL' && control?.steps[stage] === 'FAIL')
  if (shared.length) {
    hints.push(`${shared.map(k => stages[k]).join('、')}在原生对照也失败，先核对上游交互、接口和测试定位，再判断是否需要兼容补偿。`)
  }
  for (const api of row.errors.filter(e => methods.includes(e))) {
    if (!row.features?.missing.includes(api) || control?.errors.includes(api)) continue
    const parts = api.split('.')
    const key = parts.pop()
    const target = parts.join('.') || 'window'
    hints.push(`检测到 \`${api}\` 调用失败且接口缺失。复核 dsh-compat.js 的 \`provide(${target}, '${key}', …)\`，只在 undefined 时补齐。先在 test-dsh-compat.mjs 验证缺失和原生引用不变。${review[api] || ''}`)
  }
  if (row.features?.nativeURL === false && !row.features.resource &&
      (row.steps.preview === 'FAIL' || row.steps.devices === 'FAIL')) {
    hints.push(advice.preview)
  }
  if (!hints.length && row.waitingFor === '侧边栏可操作') {
    hints.push('检查启动引导、模态遮挡与侧边栏展开状态。先确认菜单可操作，再排查会话内容。')
  }
  // One missing API can break several unrelated views. Prefer direct
  // evidence over a list of guesses about every subsequent failed click.
  if (!hints.length) {
    for (const stage of Object.keys(stages)) if (row.steps[stage] === 'FAIL') hints.push(advice[stage])
  }
  if (row.errors.length && !hints.length) hints.push('有未处理的页面异常。用报告中的版本在临时 profile 复现，核对首次失败的调用与原生对照。')
  return hints
}

export function markdown(report) {
  const lines = [`## DSH WebView · ${report.source} · ${report.status}`, '']
  if (report.dsh) lines.push(`DSH \`${report.dsh}\`，Web \`${report.web}\`，安装锁 SHA-256 \`${report.lock}\``, '')
  if (report.status === 'UNCHANGED') lines.push('与上次通过的检查输入一致。本次仅刷新依赖锁，未启动浏览器。', '')
  if (report.error) lines.push(`**检查未完成**　${report.error}`, '')
  if (report.rows.length) {
    const titles = ['Chromium', ...Object.values(stages), '帧 ↑/↓', '异常或中断点']
    lines.push('| ' + titles.join(' | ') + ' |', '| ' + titles.map(() => '---').join(' | ') + ' |')
    for (const row of report.rows) {
      const cells = Object.keys(stages).map(k => row.steps[k] === 'PASS' ? '✓' : row.steps[k] || '—')
      const errors = [row.blocked, row.waitingFor, ...row.errors].filter(Boolean)
      lines.push('| ' + [row.version, ...cells, row.frames || '—', errors.join(', ') || '—'].join(' | ') + ' |')
    }
    lines.push('', '帧数按首次打开、重载后分别记录。— 表示未执行或无数据。桌面 Chromium 不能替代 Android 真机验收。', '')
    for (const [hint, versions] of Map.groupBy(report.rows.flatMap(r => r.hints.map(h => [h, r.version])), v => v[0])) {
      lines.push(`- ${versions.map(v => v[1]).join('、')}　${hint}`)
    }
    if (report.rows.some(r => r.features)) lines.push('', '### 本次观察到的补偿', '')
    for (const { version, features } of report.rows) {
      if (!features) continue
      const applied = [...(features.supplied ?? []), ...(features.fallback ?? [])]
      if (!features.nativeURL && features.resource) applied.push('resourceUrl')
      lines.push(`- ${version}　${applied.join('、') || '无'}`)
    }
  }
  return lines.join('\n') + '\n'
}
