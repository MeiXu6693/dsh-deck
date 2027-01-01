// Maintainer tool only. Normal builds, installations and wakes never request speech.
// From an authorized DSH environment (eight billable requests, no retries):
//   node tools/harness/generate-wake-replies.mjs --generate /path/to/dsh /tmp/new-pack
// Or reuse the original DSH PCM files without contacting a provider:
//   node tools/harness/generate-wake-replies.mjs --prepare /path/to/pcm /tmp/new-pack
// Listen before copying only wake_*.pcm into app/src/main/res/raw.
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'

const rate = 24_000
const phrases = { hello: '你好，请说', listening: '我在听', here: '在呢', gua: '呱' }
const voices = ['stella', 'tide']
const jobs = voices.flatMap(voice => Object.entries(phrases).map(([id, text]) => ({
  text, voice, file: voice + '_' + id + '.pcm',
})))

// Signed 16-bit little-endian mono PCM. Retain a 20 ms margin on either side.
export function prepareReplyPcm(pcm, text) {
  if (pcm.length % 2) throw Error('Incomplete sample')
  const margin = rate / 50
  let start = 0, end = pcm.length / 2
  while (start < end && Math.abs(pcm.readInt16LE(start * 2)) < 100) start++
  while (end > start && Math.abs(pcm.readInt16LE((end - 1) * 2)) < 100) end--
  if (end - start < rate * 0.05 || end - start > rate * 2) throw Error('Invalid speech duration')
  start = Math.max(0, start - margin)
  end = Math.min(pcm.length / 2, end + margin)
  const croak = text === phrases.gua
  if (croak) end = Math.min(end, start + rate * 0.4)
  const clip = Buffer.from(pcm.subarray(start * 2, end * 2))
  if (croak) {
    for (let i = 0; i < margin; i++) {
      const pos = clip.length - (i + 1) * 2
      clip.writeInt16LE(Math.round(clip.readInt16LE(pos) * i / margin), pos)
    }
  }
  return clip
}

export async function generate(tts, raw) {
  const { selected, providers } = tts.snapshot()
  const provider = providers.find(p => p.id === selected)
  if (provider?.id !== 'deepseek-tts' || provider.availability.phase !== 'ready' ||
      provider.audio.encoding !== 'pcm-s16le' || provider.audio.sampleRate !== rate ||
      !voices.every(v => provider.voices.includes(v))) throw Error('DSH Read Aloud is unavailable')
  // Resolve all requests before sending any. Preserve the saved read-aloud voice.
  const specs = jobs.map(({ text, voice }) => tts.resolve({ text, voice }))
  await mkdir(raw)
  for (const [i, spec] of specs.entries()) {
    const parts = []
    let total = 0
    for await (const part of tts.synthesize(spec, AbortSignal.timeout(30_000))) {
      if (!(part instanceof Uint8Array) || (total += part.length) > 4 * rate * 2) throw Error('Invalid PCM')
      parts.push(Buffer.from(part))
    }
    await writeFile(join(raw, jobs[i].file), Buffer.concat(parts), { flag: 'wx' })
  }
}

async function fromDsh(root, raw) {
  if (!process.env.DSH_HOME) throw Error('Set DSH_HOME to an authorized DSH profile')
  const req = createRequire(join(root, 'package.json'))
  const load = name => import(req.resolve('@deepseek-ai/' + name))
  const { Context } = await load('cordis')
  const { loadLayeredEnv } = await load('dsh-app-boot')
  const { installProxyFromEnvironment } = await load('dsh-http-proxy')
  const ctx = new Context()
  const env = loadLayeredEnv('wake-replies', root, () => {})
  const close = await installProxyFromEnvironment(env, () => {})
  try {
    ctx.provide('launchEnvironment', env)
    for (const name of ['dsh-credentials-local', 'dsh-authorization', 'dsh-deepseek-account', 'dsh-deepseek-auth']) {
      await ctx.plugin((await load(name)).default, name === 'dsh-credentials-local' ? { watch: false } : {})
    }
    await ctx.plugin((await load('dsh-text-to-speech')).default, { defaultProvider: 'deepseek-tts' })
    await ctx.plugin(await load('dsh-text-to-speech-deepseek'))
    const tts = ctx.get('textToSpeech')
    for (let i = 0; i < 50 && !tts.snapshot().providers.some(p => p.availability.phase === 'ready'); i++) await delay(100)
    await generate(tts, raw)
  } finally {
    await ctx.fiber.dispose()
    await close()
  }
}

async function main(mode, input, output) {
  if (!['--generate', '--prepare'].includes(mode) || !input || !output) throw Error('Invalid arguments')
  await mkdir(output)
  const raw = mode === '--prepare' ? resolve(input) : join(output, 'originals')
  if (mode === '--generate') await fromDsh(resolve(input), raw)
  for (const { file, text } of jobs) {
    const clip = prepareReplyPcm(await readFile(join(raw, file)), text)
    await writeFile(join(output, 'wake_' + file), clip, { flag: 'wx' })
    console.log(file, text, Math.round(clip.length * 500 / rate), 'ms')
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  await main(...process.argv.slice(2)).catch(() => {
    console.error('Wake pack incomplete. Check arguments, input files or DSH Read Aloud before retrying.')
    process.exitCode = 1
  })
}
