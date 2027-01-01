import assert from 'node:assert/strict'
import { mkdtemp, readFile, readdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { generate, prepareReplyPcm } from './generate-wake-replies.mjs'

const phrases = { hello: '你好，请说', listening: '我在听', here: '在呢', gua: '呱' }
const voices = ['stella', 'tide']
const rate = 24_000

test('both installed DSH packs have four distinct playable clips with one short croak', async () => {
  const clips = []
  for (const voice of voices) {
    for (const id of Object.keys(phrases)) {
      const pcm = await readFile(join(import.meta.dirname, '../../app/src/main/res/raw/wake_' + voice + '_' + id + '.pcm'))
      assert.ok(pcm.length % 2 === 0 && pcm.length >= rate / 10 && pcm.length <= rate * 4.2)
      assert.ok(pcm.some((_, i) => !(i % 2) && Math.abs(pcm.readInt16LE(i)) > 100))
      if (id === 'gua') {
        assert.ok(pcm.length <= rate * 0.4 * 2)
        assert.equal(pcm.readInt16LE(pcm.length - 2), 0)
      }
      assert.ok(!clips.some(other => other.equals(pcm)))
      clips.push(pcm)
    }
  }
  assert.equal(clips.length, 8)
})

test('clip preparation preserves the source and rejects invalid speech', () => {
  const pcm = Buffer.concat([Buffer.alloc(2000), Buffer.alloc(rate, 7), Buffer.alloc(2000)])
  const original = Buffer.from(pcm)
  assert.deepEqual(prepareReplyPcm(pcm, '在呢'), pcm.subarray(1040, -1040))
  const short = prepareReplyPcm(pcm, '呱')
  assert.equal(short.length, 19200)
  assert.deepEqual(short.subarray(0, -960), pcm.subarray(1040, 1040 + 19200 - 960))
  assert.equal(short.readInt16LE(short.length - 2), 0)
  assert.deepEqual(original, pcm)
  for (const invalid of [Buffer.alloc(0), Buffer.alloc(rate), pcm.subarray(1), Buffer.alloc(rate * 5, 7)]) {
    assert.throws(() => prepareReplyPcm(invalid, '呱'))
  }
})

test('maintenance generation pins both voices before consuming a single DSH stream', async t => {
  const dir = await mkdtemp(join(tmpdir(), 'deck-voice-'))
  t.after(() => rm(dir, { recursive: true, force: true }))
  const provider = {
    id: 'deepseek-tts', voice: 'tide', voices: ['stella'], availability: { phase: 'ready' },
    audio: { encoding: 'pcm-s16le', sampleRate: rate },
  }
  const requests = []
  const expected = voices.flatMap(voice => Object.values(phrases).map(text => ({ text, voice })))
  const tts = {
    snapshot: () => ({ selected: provider.id, providers: [provider] }),
    resolve(request) { requests.push(request); return request },
    async *synthesize(spec, signal) {
      assert.deepEqual(requests, expected)
      assert.equal(signal.aborted, false)
      const i = requests.indexOf(spec)
      yield Uint8Array.of(i)
      yield Uint8Array.of(42)
    },
  }
  const raw = join(dir, 'originals')
  await assert.rejects(generate(tts, raw), /unavailable/)
  assert.deepEqual(requests, [])
  provider.voices = voices
  await generate(tts, raw)
  assert.equal(provider.voice, 'tide')
  assert.equal((await readdir(raw)).length, 8)
  let index = 0
  for (const voice of voices) {
    for (const id of Object.keys(phrases)) {
      assert.deepEqual(await readFile(join(raw, voice + '_' + id + '.pcm')), Buffer.from([index++, 42]))
    }
  }
})
