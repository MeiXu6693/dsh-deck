// Module locations belong to this host generation. Never edit plugin or session text.
import { dirname, join } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

export const configDir = dirname(fileURLToPath(import.meta.url))
export const runtimeDir = process.env.DECK_HARNESS_RUNTIME || '/opt/deck-harness'
export function dshModule(name) {
  return import(pathToFileURL(join(runtimeDir, 'node_modules', '@deepseek-ai', name, 'lib/index.js')).href)
}
