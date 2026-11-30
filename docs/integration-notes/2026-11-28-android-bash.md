# Android Bash backend integration note (2026-11-28)

The Bash work adds one control operation to the SDK host:

- `HarnessHostControl.sessionCwd(id)` calls `session/cwd`.
- `deck-host-control.mjs` answers with `sessionPersistence.stat(id).header.cwd`
  for every persisted session, including subagent sessions. The existing
  `session/directory` operation still excludes subagents for the Android phone
  tool binding.

Reason: the confined Bash backend resolves the workspace from the trusted
session id and its persisted cwd. A subagent has its own persisted session and
must not fall back to a provider-supplied path. No other control behavior
changes.

Files touched for this note: `HarnessHostControl.kt` and
`deck-host-control.mjs`. `HarnessSdkSessionHost.kt` is untouched.
