// 用纯 JS 实现的 glob/grep，替代会在 PRoot 内启 rg 的 tool-fs-search。
// 本文件只做 DSH 工具封装；搜索逻辑在 deck-fs-search-core.mjs（零依赖、零 spawn）。

// 运行时路径固定为 /opt/deck-harness；宿主单测可以用环境变量指到本地 node_modules，
// 这是显式覆盖，不是静默回退（默认值仍是设备上的真实路径）。
const TOOLS_MODULE = process.env.DECK_DSH_TOOLS_MODULE ?? '/opt/deck-harness/node_modules/@deepseek-ai/dsh-tools/lib/index.js'
const { defineTool } = await import(TOOLS_MODULE)
import { DEFAULTS, FsSearchError, globSearch, grepSearch } from './deck-fs-search-core.mjs'

export const name = 'deck-fs-search'
export const inject = ['tools']

const num = (entry) => {
  if (typeof entry === 'number' && Number.isFinite(entry)) return entry
  if (entry !== undefined && entry !== null && typeof entry.get === 'function') {
    const value = entry.get()
    return typeof value === 'number' && Number.isFinite(value) ? value : undefined
  }
  return undefined
}

function resolveSettings(config) {
  const out = { ...DEFAULTS }
  if (config === undefined || config === null) return out
  for (const key of Object.keys(DEFAULTS)) {
    const value = config[key]
    if (Array.isArray(value)) { out[key] = value; continue }
    const scalar = num(value)
    if (scalar !== undefined) out[key] = scalar
    else if (typeof value === 'string' && value !== '') out[key] = value
  }
  return out
}

function explain(error) {
  if (error instanceof FsSearchError) return `${error.code}: ${error.message}`
  return error instanceof Error ? error.message : String(error)
}

function withDeadline(promise, ms) {
  let timer
  const timeout = new Promise((_, reject) => {
    timer = setTimeout(() => reject(new Error(`FS_TIMEOUT: 搜索超过 ${ms}ms，已中止等待；请缩小 path/pattern`)), ms)
  })
  return Promise.race([promise, timeout]).finally(() => clearTimeout(timer))
}

function truncationNote(value) {
  if (value.truncated !== true) return ''
  const reason = value.truncatedReason ?? 'limit'
  return `\n[结果已截断] 原因=${reason}；已扫描文件=${value.scanned?.files ?? 0}。请缩小 path/pattern 后重试。`
}

function skippedNote(value) {
  const head = Array.isArray(value.skipped) ? value.skipped : []
  if (head.length === 0) return ''
  const lines = head.slice(0, 10).map((item) => `  - ${item.path} (${item.reason})`)
  const total = typeof value.skippedTotal === 'number' ? value.skippedTotal : head.length
  return `\n[跳过 ${total} 项，以下为前 ${lines.length} 项]\n${lines.join('\n')}`
}

const scannedSchema = {
  type: 'object',
  additionalProperties: false,
  properties: {
    files: { type: 'number', required: true },
    dirs: { type: 'number', required: true },
  },
}

const skippedSchema = {
  type: 'array',
  required: true,
  items: {
    type: 'object',
    additionalProperties: false,
    properties: {
      path: { type: 'string', required: true },
      reason: { type: 'string', required: true },
    },
  },
}

function globTool(settings) {
  return defineTool({
    name: 'glob',
    description: 'Find files (not directories) under the workspace whose path matches a glob pattern. Pure JS: no ripgrep, no subprocess. Patterns support **, *, ?, {a,b} and [abc]; a pattern without / matches the basename at any depth. Skips .git, node_modules, .dsh and .deck-*; does not follow symlinks. Results are sorted; truncated results say so explicitly.',
    parameters: {
      pattern: { type: 'string', required: true, description: 'Glob pattern, e.g. "**/*.kt" or "*.md".' },
      path: { type: 'string', description: 'Directory to search, relative to the workspace. Defaults to the workspace root.' },
    },
    timeoutMs: settings.timeoutMs + 5000,
    isConcurrencySafe: () => true,
    output: {
      schema: {
        type: 'object',
        additionalProperties: false,
        properties: {
          root: { type: 'string', required: true },
          paths: { type: 'array', required: true, items: { type: 'string' } },
          truncated: { type: 'boolean', required: true },
          truncatedReason: { type: 'string' },
          scanned: { ...scannedSchema, required: true },
          skipped: skippedSchema,
          skippedTotal: { type: 'number', required: true },
        },
      },
      render: (_args, value) => [{
        type: 'text',
        text: `root: ${value.root}\n` + (value.paths.length === 0 ? '(没有匹配的文件)' : value.paths.join('\n')) + truncationNote(value) + skippedNote(value),
      }],
    },
    async execute(args) {
      try {
        process.stderr.write('[deck] glob enter path=' + String(args?.path ?? '') + '\n')
        const value = await withDeadline(globSearch(args, settings), settings.timeoutMs + 2000)
        process.stderr.write('[deck] glob exit\n')
        return value
      } catch (error) {
        process.stderr.write('[deck] glob error: ' + (error && error.message) + '\n')
        throw new Error(explain(error))
      }
    },
  })
}

function grepTool(settings) {
  return defineTool({
    name: 'grep',
    description: 'Search file contents with a JavaScript regular expression. Pure JS: no ripgrep, no subprocess. Returns matching lines with 1-based line numbers, grouped and sorted by path. Skips .git, node_modules, .dsh, .deck-*, symlinks, binary files and files larger than the configured cap; every skipped file is reported. Truncated results say so explicitly; an invalid regex or an out-of-workspace path is an error, never an empty result.',
    parameters: {
      pattern: { type: 'string', required: true, description: 'JavaScript regular expression.' },
      path: { type: 'string', description: 'File or directory to search, relative to the workspace.' },
      include: { type: 'string', description: 'Optional single glob filter for file paths, e.g. "*.kt".' },
    },
    timeoutMs: settings.timeoutMs + 5000,
    isConcurrencySafe: () => true,
    output: {
      schema: {
        type: 'object',
        additionalProperties: false,
        properties: {
          root: { type: 'string', required: true },
          matches: {
            type: 'array',
            required: true,
            items: {
              type: 'object',
              additionalProperties: false,
              properties: {
                path: { type: 'string', required: true },
                lineNumber: { type: 'number', required: true },
                line: { type: 'string', required: true },
              },
            },
          },
          truncated: { type: 'boolean', required: true },
          truncatedReason: { type: 'string' },
          scanned: { ...scannedSchema, required: true },
          skipped: skippedSchema,
          skippedTotal: { type: 'number', required: true },
        },
      },
      render: (_args, value) => {
        const body = value.matches.length === 0
          ? '(没有匹配的行)'
          : value.matches.map((m) => `${m.path}:${m.lineNumber}:${m.line}`).join('\n')
        return [{ type: 'text', text: `root: ${value.root}\n${body}` + truncationNote(value) + skippedNote(value) }]
      },
    },
    async execute(args) {
      try {
        process.stderr.write('[deck] grep enter path=' + String(args?.path ?? '') + '\n')
        const value = await withDeadline(grepSearch(args, settings), settings.timeoutMs + 2000)
        process.stderr.write('[deck] grep exit\n')
        return value
      } catch (error) {
        process.stderr.write('[deck] grep error: ' + (error && error.message) + '\n')
        throw new Error(explain(error))
      }
    },
  })
}

export function apply(ctx, config) {
  const settings = resolveSettings(config)
  ctx.tools.register(globTool(settings))
  ctx.tools.register(grepTool(settings))
  process.stderr.write('[deck] fs-search registered (pure JS, root=' + settings.workspaceRoot + ')\n')
}
