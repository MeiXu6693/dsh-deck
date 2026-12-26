import { build } from 'esbuild'
import { readFile, readdir, writeFile, mkdir } from 'node:fs/promises'
import { resolve, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'
import { execFileSync } from 'node:child_process'

process.chdir(dirname(fileURLToPath(import.meta.url)))
const revision = 'a3f2a262342fc2773c0026d7d2f78265effb84fc'
const root = resolve(process.env.REMOTE_SOURCE || '../../../upstream')
const source = resolve(root, 'packages')
const output = resolve('../../app/src/main/assets/remote')
const actual = execFileSync('git', ['-C', root, 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim()
if (actual !== revision || execFileSync('git', ['-C', root, 'status', '--porcelain', '--', 'packages', 'LICENSE']).length) {
  throw Error('Expected a clean ds-harness-remote checkout at ' + revision)
}
await mkdir(output, { recursive: true })
const result = await build({
  entryPoints: ['client.js'], outfile: resolve(output, 'app.js'), minify: true,
  tsconfigRaw: { compilerOptions: { useDefineForClassFields: true } },
  bundle: true, format: 'iife', target: 'chrome110', platform: 'browser',
  legalComments: 'inline', metafile: true, nodePaths: [resolve('node_modules')],
  alias: {
    '@source': source,
    '@ds-harness-remote/protocol/base64url': resolve(source, 'protocol/src/base64url.ts'),
    ...Object.fromEntries(['protocol', 'crypto', 'webrtc', 'client-core'].map(
      name => ['@ds-harness-remote/' + name, resolve(source, name, 'src/index.ts')])),
    'ds-harness-remote-p2p': resolve(source, 'p2p/src/index.ts'),
    'node:crypto': resolve('crypto-adapter.js'),
  },
  inject: [resolve('crypto-adapter.js')],
})
const notices = ['ds-harness-remote ' + revision + '\n' + await readFile(resolve(root, 'LICENSE'), 'utf8')]
const deps = new Set()
for (const path of Object.keys(result.metafile.inputs)) {
  const match = path.match(/^(.+\/)?node_modules\/((?:@[^/]+\/)?[^/]+)\//)
  if (match) deps.add(match[0])
}
for (const dir of [...deps].sort()) {
  const { name, version } = JSON.parse(await readFile(dir + 'package.json', 'utf8'))
  const file = (await readdir(dir)).find(s => /^li[cs]en[cs]e(\..*)?$/i.test(s))
  if (!file && name === 'qrcode-generator') {
    const license = await readFile(resolve(root, 'LICENSE'), 'utf8')
    notices.push(name + ' ' + version + '\n' + license.replace('2026 DSH Remote contributors', '2009 Kazuhiko Arase'))
    continue
  }
  if (!file) throw Error('Missing license for ' + name)
  notices.push(name + ' ' + version + '\n' + await readFile(dir + file, 'utf8'))
}
await writeFile(resolve(output, 'licenses.txt'), notices.join('\n\n'))
