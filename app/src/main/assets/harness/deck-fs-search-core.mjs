// Deck 的纯 JS 文件搜索：glob + grep，不 spawn、不依赖 rg。
//
// 为什么必须这样：Android 上 DSH host 跑在 PRoot 里，tracee 一旦 fork/exec 就会被 PRoot
// 收掉（见 HANDOFF-android-search.md 的实测），所以内置 tool-fs-search（打包 rg）一用就把
// host 打死。这里只用 node:fs 遍历与匹配，任何路径都不触发 child_process。
//
// 语义约定（与内置工具对齐，但错误更显式）：
//   - 根目录固定为 workspaceRoot（默认 /workspace），任何跑到外面的路径直接报错；
//   - 不跟随符号链接（防止跳出 workspace），跳过的项记进 skipped，不静默消失；
//   - 达到上限时返回 truncated + truncatedReason，渲染层必须把这件事说出来；
//   - 非法参数一律抛 FsSearchError，绝不返回空数组冒充“没找到”。

import { promises as fs } from 'node:fs'
import path from 'node:path'

export const DEFAULTS = {
  workspaceRoot: '/workspace',
  maxDepth: 8,
  maxScannedFiles: 300,
  maxScannedDirs: 200,
  maxFileBytes: 1024 * 1024,
  maxMatches: 200,
  maxResults: 200,
  maxLineBytes: 400,
  timeoutMs: 2000,
  skipDirNames: ['.git', 'node_modules', '.dsh'],
  skipDirPrefixes: ['.deck-'],
}

export class FsSearchError extends Error {
  constructor(code, message, detail) {
    super(message)
    this.name = 'FsSearchError'
    this.code = code
    this.detail = detail
  }
}

const fail = (code, message, detail) => {
  throw new FsSearchError(code, message, detail)
}

function settings(base) {
  const merged = { ...DEFAULTS }
  if (base !== undefined && base !== null) {
    for (const key of Object.keys(DEFAULTS)) {
      const value = base[key]
      if (value === undefined || value === null) continue
      merged[key] = value
    }
  }
  return merged
}

/** 只允许 workspace 内的路径；越界是错误，不是“空结果”。 */
export function resolveInside(workspaceRoot, requested) {
  const root = path.resolve(workspaceRoot)
  const target = requested === undefined || requested === null || requested === ''
    ? root
    : path.resolve(root, String(requested))
  if (target !== root && !target.startsWith(root + path.sep)) {
    fail('FS_ROOT_OUTSIDE_WORKSPACE', `路径不在 workspace 内：${requested}`, { root, target })
  }
  return target
}

function displayPath(workspaceRoot, absolute) {
  const root = path.resolve(workspaceRoot)
  if (absolute === root) return '.'
  return path.relative(root, absolute).split(path.sep).join('/')
}

function escapeRegExp(text) {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/** glob → RegExp。支持 ** * ? {a,b} [abc]；其它字符按字面量。 */
export function compileGlob(pattern) {
  if (typeof pattern !== 'string' || pattern.trim() === '') {
    fail('FS_INVALID_GLOB', 'glob 的 pattern 不能为空')
  }
  if (pattern.length > 1024) fail('FS_INVALID_GLOB', 'glob 的 pattern 过长（>1024）')
  if (pattern.startsWith('/')) fail('FS_INVALID_GLOB', 'glob 必须是相对路径，不能以 / 开头')
  if (pattern.split('/').includes('..')) fail('FS_INVALID_GLOB', 'glob 不能包含 ..')
  const basenameOnly = !pattern.includes('/')
  let out = ''
  let depth = 0
  for (let i = 0; i < pattern.length; i += 1) {
    const ch = pattern[i]
    if (ch === '*') {
      if (pattern[i + 1] === '*') {
        i += 1
        if (pattern[i + 1] === '/') {
          i += 1
          out += '(?:.*/)?'
        } else {
          out += '.*'
        }
      } else {
        out += '[^/]*'
      }
    } else if (ch === '?') {
      out += '[^/]'
    } else if (ch === '{') {
      depth += 1
      out += '(?:'
    } else if (ch === '}') {
      if (depth === 0) fail('FS_INVALID_GLOB', `glob 里 } 没有配对的 {：${pattern}`)
      depth -= 1
      out += ')'
    } else if (ch === ',') {
      out += depth > 0 ? '|' : ','
    } else if (ch === '[') {
      const end = pattern.indexOf(']', i + 1)
      if (end === -1) fail('FS_INVALID_GLOB', `glob 里 [ 没有配对的 ]：${pattern}`)
      out += '[' + pattern.slice(i + 1, end).replace(/\\/g, '\\\\') + ']'
      i = end
    } else {
      out += escapeRegExp(ch)
    }
  }
  if (depth !== 0) fail('FS_INVALID_GLOB', `glob 里 { 没有配对的 }：${pattern}`)
  const source = basenameOnly ? '(?:^|/)' + out + '$' : '^' + out + '$'
  try {
    return { basenameOnly, regex: new RegExp(source) }
  } catch (error) {
    return fail('FS_INVALID_GLOB', `glob 无法编译：${pattern}`, String(error))
  }
}

/** grep 的 pattern：JS 正则，禁止全局/多行标志带来的状态污染。 */
export function compileGrep(pattern) {
  if (typeof pattern !== 'string' || pattern === '') {
    fail('FS_INVALID_REGEX', 'grep 的 pattern 不能为空')
  }
  if (pattern.length > 1000) fail('FS_INVALID_REGEX', 'grep 的 pattern 过长（>1000）')
  try {
    return new RegExp(pattern)
  } catch (error) {
    return fail('FS_INVALID_REGEX', `grep 的正则不合法：${pattern}`, String(error))
  }
}

function shouldSkipDir(name, opts) {
  if (opts.skipDirNames.includes(name)) return 'excluded-directory'
  if (opts.skipDirPrefixes.some((prefix) => name.startsWith(prefix))) return 'deck-internal'
  return undefined
}

/** 迭代遍历，返回统计与跳过原因；不跟随符号链接。 */
async function* walk(startAbs, opts, stats, deadline) {
  const stack = [{ abs: startAbs, depth: 0 }]
  while (stack.length > 0) {
    if (Date.now() > deadline) {
      fail('FS_TIMEOUT', `搜索超时（${opts.timeoutMs}ms），已扫描 ${stats.files} 个文件`, stats)
    }
    const current = stack.pop()
    let entries
    try {
      entries = await fs.readdir(current.abs, { withFileTypes: true })
    } catch (error) {
      stats.skipped.push({ path: displayPath(opts.workspaceRoot, current.abs), reason: 'unreadable-directory' })
      continue
    }
    entries.sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
    stats.dirs += 1
    if (stats.dirs > opts.maxScannedDirs) {
      return { truncated: true, truncatedReason: 'maxScannedDirs' }
    }
    for (const entry of entries) {
      const abs = path.join(current.abs, entry.name)
      if (entry.isSymbolicLink()) {
        stats.skipped.push({ path: displayPath(opts.workspaceRoot, abs), reason: 'symlink' })
        continue
      }
      if (entry.isDirectory()) {
        const reason = shouldSkipDir(entry.name, opts)
        if (reason !== undefined) {
          stats.skipped.push({ path: displayPath(opts.workspaceRoot, abs), reason })
          continue
        }
        if (current.depth + 1 > opts.maxDepth) {
          stats.skipped.push({ path: displayPath(opts.workspaceRoot, abs), reason: 'max-depth' })
          continue
        }
        stack.push({ abs, depth: current.depth + 1 })
        continue
      }
      if (!entry.isFile()) continue
      stats.files += 1
      if (stats.files > opts.maxScannedFiles) {
        return { truncated: true, truncatedReason: 'maxScannedFiles' }
      }
      yield { abs, name: entry.name }
    }
  }
  return { truncated: false }
}

function summarizeSkipped(skipped, limit = 20) {
  return { head: skipped.slice(0, limit), total: skipped.length }
}

export async function globSearch(args, base) {
  const opts = settings(base)
  const compiled = compileGlob(args?.pattern)
  const startAbs = resolveInside(opts.workspaceRoot, args?.path)
  const stat = await fs.lstat(startAbs).catch(() => undefined)
  if (stat === undefined) fail('FS_PATH_NOT_FOUND', `路径不存在：${args?.path ?? '.'}`)
  if (!stat.isDirectory()) fail('FS_NOT_DIRECTORY', `glob 的 path 必须是目录：${args?.path ?? '.'}`)
  const deadline = Date.now() + opts.timeoutMs
  const stats = { files: 0, dirs: 0, skipped: [] }
  const found = []
  let truncated = false
  let truncatedReason = undefined
  const iterator = walk(startAbs, opts, stats, deadline)
  for (;;) {
    const step = await iterator.next()
    if (step.done) {
      const tail = step.value
      if (tail?.truncated) { truncated = true; truncatedReason = tail.truncatedReason }
      break
    }
    const rel = displayPath(opts.workspaceRoot, step.value.abs)
    const subject = compiled.basenameOnly ? step.value.name : rel
    if (compiled.regex.test(subject)) found.push(rel)
  }
  found.sort()
  let paths = found
  if (paths.length > opts.maxResults) {
    truncated = true
    truncatedReason = truncatedReason ?? 'maxResults'
    paths = paths.slice(0, opts.maxResults)
  }
  const skipSummary = summarizeSkipped(stats.skipped)
  return {
    root: displayPath(opts.workspaceRoot, startAbs),
    paths,
    truncated,
    ...(truncatedReason === undefined ? {} : { truncatedReason }),
    scanned: { files: stats.files, dirs: stats.dirs },
    skipped: skipSummary.head,
    skippedTotal: skipSummary.total,
  }
}

function looksBinary(buffer) {
  const end = Math.min(buffer.length, 8192)
  for (let i = 0; i < end; i += 1) if (buffer[i] === 0) return true
  return false
}

export async function grepSearch(args, base) {
  const opts = settings(base)
  const compiled = compileGrep(args?.pattern)
  const include = args?.include === undefined || args?.include === '' ? undefined : compileGlob(args?.include)
  const startAbs = resolveInside(opts.workspaceRoot, args?.path)
  const stat = await fs.lstat(startAbs).catch(() => undefined)
  if (stat === undefined) fail('FS_PATH_NOT_FOUND', `路径不存在：${args?.path ?? '.'}`)
  const deadline = Date.now() + opts.timeoutMs
  const stats = { files: 0, dirs: 0, skipped: [] }
  const matches = []
  let truncated = false
  let truncatedReason = undefined
  const files = []
  if (stat.isFile()) {
    files.push({ abs: startAbs, name: path.basename(startAbs) })
  } else if (stat.isDirectory()) {
    const iterator = walk(startAbs, opts, stats, deadline)
    for (;;) {
      const step = await iterator.next()
      if (step.done) {
        const tail = step.value
        if (tail?.truncated) { truncated = true; truncatedReason = tail.truncatedReason }
        break
      }
      files.push(step.value)
    }
  } else {
    fail('FS_NOT_DIRECTORY', `grep 的 path 不是普通文件或目录：${args?.path ?? '.'}`)
  }
  let scanned = 0
  for (const file of files) {
    if (Date.now() > deadline) {
      fail('FS_TIMEOUT', `搜索超时（${opts.timeoutMs}ms），已扫描 ${scanned} 个文件`)
    }
    const rel = displayPath(opts.workspaceRoot, file.abs)
    if (include !== undefined) {
      const subject = include.basenameOnly ? file.name : rel
      if (!include.regex.test(subject)) continue
    }
    let info
    try {
      info = await fs.stat(file.abs)
    } catch {
      stats.skipped.push({ path: rel, reason: 'unreadable-file' })
      continue
    }
    if (info.size > opts.maxFileBytes) {
      stats.skipped.push({ path: rel, reason: 'file-too-large' })
      continue
    }
    let buffer
    try {
      buffer = await fs.readFile(file.abs)
    } catch {
      stats.skipped.push({ path: rel, reason: 'unreadable-file' })
      continue
    }
    if (looksBinary(buffer)) {
      stats.skipped.push({ path: rel, reason: 'binary' })
      continue
    }
    scanned += 1
    const text = buffer.toString('utf8')
    const rows = text.split(/\r?\n/)
    for (let index = 0; index < rows.length; index += 1) {
      const line = rows[index]
      if (!compiled.test(line)) continue
      const clipped = line.length > opts.maxLineBytes ? line.slice(0, opts.maxLineBytes) + '…' : line
      matches.push({ path: rel, lineNumber: index + 1, line: clipped })
      if (matches.length >= opts.maxMatches) {
        truncated = true
        truncatedReason = truncatedReason ?? 'maxMatches'
        break
      }
    }
    if (truncated && truncatedReason === 'maxMatches') break
  }
  matches.sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : a.lineNumber - b.lineNumber))
  const skipSummary = summarizeSkipped(stats.skipped)
  return {
    root: displayPath(opts.workspaceRoot, startAbs),
    matches,
    truncated,
    ...(truncatedReason === undefined ? {} : { truncatedReason }),
    scanned: { files: scanned, dirs: stats.dirs },
    skipped: skipSummary.head,
    skippedTotal: skipSummary.total,
  }
}
