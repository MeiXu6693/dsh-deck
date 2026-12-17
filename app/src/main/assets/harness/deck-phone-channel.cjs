'use strict'

// Installed in the DSH host process by android-session-publish.cjs before any
// untrusted code starts. The payload comes from the Android host over the
// one-time startup file in /tmp and never from the process environment,
// command line, profile or plugin configuration. Only trusted host-side
// plugins loaded from this trusted config directory read it.
let payload

function install(value) {
  if (payload !== undefined) return
  if (value === null || typeof value !== 'object' || Array.isArray(value)) return
  payload = value
}

function read() {
  return payload
}

module.exports = { install, read }
