// Only the UUID helpers from the upstream Node plugin use this adapter.
import { Buffer } from 'buffer'
export { Buffer }
export const randomUUID = () => globalThis.crypto.randomUUID()
export const randomBytes = n => Buffer.from(globalThis.crypto.getRandomValues(new Uint8Array(n)))
