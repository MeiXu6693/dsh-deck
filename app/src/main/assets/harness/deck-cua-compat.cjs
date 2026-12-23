'use strict'
// Apply Deck's compatibility patch to the installed official
// @deepseek-ai/dsh-cua before the DSH host loads it. Runs on every host start;
// the marker makes it idempotent until npm replaces the package again.
// No package version is pinned: the exact source snippets below are the
// compatibility condition. If they changed, skip the whole patch.
const fs = require('node:fs')
const path = require('node:path')
const { createRequire } = require('node:module')

const MARK = '/* deck-cua-external-compat */\n'

function main() {
  const root = process.env.DECK_HARNESS_RUNTIME
  if (!root) return
  let dir = path.join(root, 'node_modules', '@deepseek-ai', 'dsh-cua')
  if (!fs.existsSync(path.join(dir, 'package.json'))) {
    try {
      const resolved = createRequire(path.join(root, 'node_modules', '@deepseek-ai', 'dsh', 'lib', 'bin.js'))
        .resolve('@deepseek-ai/dsh-cua/package.json')
      dir = path.dirname(resolved)
    } catch {
      return
    }
  }
  let version = ''
  try {
    version = JSON.parse(fs.readFileSync(path.join(dir, 'package.json'), 'utf8')).version
  } catch {
    // The package manifest is only used for diagnostics; source content decides.
  }
  const hostFile = path.join(dir, 'lib', 'index.js')
  const clientFile = path.join(dir, 'lib', 'client.js')
  try {
    const hostText = fs.readFileSync(hostFile, 'utf8')
    const clientText = fs.readFileSync(clientFile, 'utf8')
    const host = hostText.startsWith(MARK) ? hostText : MARK + patch(hostText, hostFile, HOST_EDITS)
    const client = clientText.startsWith(MARK) ? clientText : MARK + patch(clientText, clientFile, CLIENT_EDITS)
    if (host !== hostText) write(hostFile, host)
    if (client !== clientText) write(clientFile, client)
  } catch (error) {
    const label = version ? `@deepseek-ai/dsh-cua ${version}` : '@deepseek-ai/dsh-cua'
    console.warn(`[deck-cua-compat] ${label}: target source changed; external permissions patch skipped (${error.message})`)
  }
}

function patch(text, file, edits) {
  for (const [from, to] of edits) {
    const count = text.split(from).length - 1
    if (count !== 1) throw Error(`${path.basename(file)}: expected one match, got ${count}: ${from.slice(0, 80)}`)
    text = text.replace(from, to)
  }
  return text
}

function write(file, text) {
  const temp = `${file}.${process.pid}.tmp`
  fs.writeFileSync(temp, text, 'utf8')
  fs.renameSync(temp, file)
}

const HOST_EDITS = [
  [
    'macos: backend.capabilities.platform === "macos",',
    'macos: backend.capabilities.platform === "macos",\n\t\texternalSystemPermissions: backend.capabilities.systemPermissions === "external",',
  ],
  [
    'new CuaAccess(ctx, policy, control, options.permissionParameters, options.systemInputBlocked, options.systemInputEntry);',
    'new CuaAccess(ctx, policy, control, options.permissionParameters, options.systemInputBlocked, options.systemInputEntry, options.externalSystemPermissions);',
  ],
  [
    'constructor(ctx, policy, control, permissionParameters, systemInputBlocked, systemInputEntry) {',
    'constructor(ctx, policy, control, permissionParameters, systemInputBlocked, systemInputEntry, externalSystemPermissions) {',
  ],
  [
    'this.systemInputEntry = systemInputEntry;',
    'this.systemInputEntry = systemInputEntry;\n\t\t\tthis.externalSystemPermissions = externalSystemPermissions;',
  ],
  [
    '\t\tasync systemStatus() {\n\t\t\treturn systemPermissions.parse(await this.control("permissionStatus", {}));\n\t\t}',
    '\t\tasync systemStatus() {\n\t\t\tif (this.externalSystemPermissions) return { platform: "external" };\n\t\t\treturn systemPermissions.parse(await this.control("permissionStatus", {}));\n\t\t}',
  ],
  [
    '\thelper: permissionProcess\n})]);',
    '\thelper: permissionProcess\n}), z.object({\n\tplatform: z.literal("external")\n})]);',
  ],
]

const CLIENT_EDITS = [
  [
    '"helper":zod.z.object({"path":zod.z.union([zod.z.undefined(),zod.z.string()]).optional(),"name":zod.z.union([zod.z.undefined(),zod.z.string()]).optional()})})]);let _deepseek_ai_dsh_cua_cuaAccess_retryApproval_parameter_0$schema$value;',
    '"helper":zod.z.object({"path":zod.z.union([zod.z.undefined(),zod.z.string()]).optional(),"name":zod.z.union([zod.z.undefined(),zod.z.string()]).optional()})}),zod.z.object({"platform":zod.z.literal(`external`)})]);let _deepseek_ai_dsh_cua_cuaAccess_retryApproval_parameter_0$schema$value;',
  ],
  [
    'function systemReady(system){switch(system.platform){case`darwin`:return system.accessibility&&system.screenRecording;case`windows`:return system.sessionLocked===false&&system.captureAvailable;default:return assertNever(system)}}',
    'function systemReady(system){switch(system.platform){case`darwin`:return system.accessibility&&system.screenRecording;case`windows`:return system.sessionLocked===false&&system.captureAvailable;case`external`:return true;default:return assertNever(system)}}',
  ],
  [
    'const observed=state.system.value;const windows=observed?.platform===`windows`||observed===null&&state.windowsProvider.value===true;',
    'const observed=state.system.value;const external=observed?.platform===`external`;const windows=observed?.platform===`windows`||observed===null&&state.windowsProvider.value===true;',
  ],
  [
    '(0,react_jsx_runtime.jsxs)(`section`,{className:PermissionPanel_module_css_default.panel,"aria-label":t(`title`),children:[',
    '!external&&(0,react_jsx_runtime.jsxs)(`section`,{className:PermissionPanel_module_css_default.panel,"aria-label":t(`title`),children:[',
  ],
  [
    'const showPreview=props.desktopApp&&featureShown(state.previewAvailable);',
    'const showPreview=(props.desktopApp||state.system.value?.platform===`external`)&&featureShown(state.previewAvailable);',
  ],
]

main()
