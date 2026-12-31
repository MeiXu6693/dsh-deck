import { readFileSync } from 'node:fs'

// Mirror AssetManager.bundleScript for node -e and --require in a disposable host.
const assets = new URL('../../../app/src/main/assets/harness/', import.meta.url)
const read = name => readFileSync(new URL(name, assets), 'utf8')
export const bundleScript = entry => read('deck-bundle-layout.cjs') + '\n' + read(entry)
