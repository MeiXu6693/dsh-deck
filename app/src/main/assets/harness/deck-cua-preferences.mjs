// Use the runtime's CUA preferences, first-use gate and approval deadlines.
// Loading the desktop client would ask Android for macOS/Windows systemStatus.
import { dshModule } from './deck-runtime.mjs'
export const { Config, apply } = await dshModule('dsh-cua')
