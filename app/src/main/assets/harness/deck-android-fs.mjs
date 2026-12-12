import { dirname } from 'node:path'
import { dshModule } from './deck-runtime.mjs'
import { currentGrant, checkToolPath } from './deck-android-policy.mjs'

const { SandboxedFileSystem } = await dshModule('dsh-fs-sandbox')
const { FsError } = await dshModule('dsh-fs')

// An approved file operation still uses DSH's canonicalized workspace checks.
// It cannot substitute another file, an arbitrary application path or an entire drive.
export default class DeckFiles extends SandboxedFileSystem {
  async resolve(path, options) {
    const target = await super.resolve(path, options)
    checkToolPath(target.targetKey)
    return target
  }
  async checkedTarget(target, policy = this.ctx.sandboxPolicy.resolve()) {
    if (policy.mode !== 'danger-full-access') return super.checkedTarget(target, policy)
    const grant = currentGrant(policy)
    if (!grant || grant.command !== undefined) throw new FsError('Deck sandbox [files] missing approval', 'FS_SANDBOX_DENIED')
    const fresh = await this.resolve(target.displayPath)
    const workspace = policy.workspaceRoot
    const extra = grant.target !== workspace && fresh.targetKey === grant.target ? [dirname(grant.target)] : []
    return super.checkedTarget(fresh, { ...policy, mode: 'workspace-write', additionalWritableRoots: extra })
  }
}
