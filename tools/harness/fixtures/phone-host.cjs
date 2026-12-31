// Local, disposable test endpoint. No Android connection or model request.
const fs = require('node:fs')
const { createRequire } = require('node:module')
const { join } = require('node:path')
const home = process.env.DSH_HOME
if (!require(join(process.env.DECK_TEST_CONFIG, 'deck-cua-compat.cjs')).ready) {
  throw Error('Web preload rejected the selected bundle')
}
const fromProfile = createRequire(join(home, 'profiles/web/package.json'))
const { hostId, phone, control } = JSON.parse(fs.readFileSync(join(home, 'fixture.json')))
require(join(process.env.DECK_TEST_CONFIG, 'deck-phone-channel.cjs')).install({ control })
fromProfile('dsh-deck-bridge/phone-channel').install({ hostId, phone })
