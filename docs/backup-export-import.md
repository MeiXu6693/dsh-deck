# Legacy Android backup format

The old native Settings screen for backup and restore has been removed. This
document describes version 1 of the ZIP format for maintainers working with
existing exports. It does not describe a backup of a DSH workspace.

## Why a backup is needed

Secrets are AES-GCM encrypted with AndroidKeyStore keys, and uninstall invalidates
those keys, so raw files cannot be carried to a differently signed install. Android
Auto Backup is off for this app, and the private data directory cannot be pulled
from a non-rooted phone. Only the original installation holds the KeyStore keys needed to decrypt the data.

## What it does

`BackupEngine` walks the app's files directory and SharedPreferences, decrypts
every encrypted file with its own KeyStore key, and packs the plaintext into one
ZIP with a `manifest.json` (backup format version 1). Import validates the whole
ZIP first (manifest, version, entry list, paths), then re-encrypts every secret
under the fresh install's KeyStore keys.

Included: providers and keys, chats, personas, skills, memory, workflows, saved
checklists, task runs, proactive data, and settings (including web search/fetch,
voice/speech, calls, SMS login consent, and device directory settings).
Not included: wireless-debugging pairing (re-pair after import), the accessibility
service setting (turn it back on in Android Settings), the sandbox workspace, and
file library attachments. The sandbox workspace and library attachments are
deliberately left out because they can be very large.

The ZIP contains secrets in plaintext. Keep it private and delete it when it is no longer needed.

## After an import

Providers, chats and memory are loaded once at startup and cached in memory, so
the restored data only takes effect after a restart. Wireless debugging must be paired again and accessibility enabled separately.

## Code

- `app/src/main/java/com/meixu6693/dshdeck/backup/BackupEngine.kt`: the ZIP
  engine, the encrypted-file registry, and the manifest. Pure JVM, no Android
  APIs, so unit tests run it with a fake `KeyCipher`.
- `app/src/main/java/com/meixu6693/dshdeck/backup/BackupPrefs.kt`: the
  SharedPreferences values that are stored as base64 ciphertext, and the XML
  transform that decrypts them on export and re-encrypts them on import.
- `app/src/test/java/com/meixu6693/dshdeck/backup/BackupEngineTest.kt`:
  round-trip with two different keys, corrupt ZIP, unknown future format
  version, and import over existing data.
