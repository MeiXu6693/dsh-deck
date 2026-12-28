# Appine runtime inputs

The default runtime is [Janux](../janux/README.md). To build Appine, run `python3 tools/appine/prepare_runtime.py`, pass `-PdeckRuntime=appine` to Gradle and `--backend appine` to the APK audit. For local development signing pass `--appine` to `sign-dev.sh`.

The [recipe](../../app/src/main/assets/appine/MANIFEST.json) defines the supported platform and verified input digests. The APK contains the Appine JNI library, startup scripts, a reviewed set of host assets and the npm lock. Debian, Node and npm packages download after the user chooses a channel.

## Verify a build

See the [developer guide](../../docs/dev/README.en.md) for prerequisites. The [shared checks](../maintenance/verify.sh) run the same commands in CI.

```sh
bash tools/maintenance/verify.sh host app
```

The [preparation step](prepare_runtime.py) downloads the library from the recipe, verifies its size and digest, then atomically replaces the cache entry and APK input. For an offline build, set `DECK_APPINE_INPUTS` to a directory containing `libappine.so`. An invalid offline input fails without a network request or a change to the supplied file. The [APK audit](verify-apk.py) uses [the same contract](runtime_contract.py) for development and release builds. It checks paths, ABI, executable assets, lock contents and library bytes. Release identity and signing are verified separately.

## Change npm dependencies

Edit [the runtime package manifest](../harness/package.json) and use the Node version from [CI](../../.github/workflows/ci.yml). Run these commands from the repository root.

```sh
python3 tools/appine/lock.py --write
bash tools/maintenance/verify.sh jvm host app
```

The [lock tool](lock.py) resolves for Linux arm64 with glibc in a temporary directory. It validates registry metadata, integrity fields and the bundled plugins, then checks resolution offline with an empty cache. It updates the lock and its recipe digest together. Review both diffs. Without `--write` the tool only checks for drift. The installer reads the verified lock to build its npm manifest. It uses `npm ci` when the chosen DSH version matches and resolves the selected DSH version otherwise.

## Change a runtime input

For an Appine-only update, check the public JNI signatures and open a disposable copy of a previous store with the candidate library. Verify Node startup and persistent reads and writes across restarts. After confirming compatibility, add the previous library SHA-256 to `BundledRuntime.compatibleStoreWriters` and recheck any older entries. Keep the existing installation receipt and DSH selection. The APK and unfinished imports still require the exact current library. An unrecognized store must remain untouched until compatibility is established.

Verify the upstream source before changing a pin. Check Node against its signed checksums. For alternate compressed Debian layers, verify individual lengths and hashes, then compare the decompressed tar streams and the upstream image digest. Change the environment generation for incompatible layouts. Keep the exact source and license links for distributed native components.

[First boot](../../app/src/main/assets/appine/init.sh) uses the Debian keyring, approved mirrors and the system trust store. Preserve signature and digest checks across retries. [Device verification](../device-probes/README.md) covers the installed environment. Exercise interrupted downloads, low disk space, cancellation, restart, workspace permissions and failed updates separately. A failed update must preserve the active release.

## Corresponding source

- [Deck source](https://github.com/MeiXu6693/dsh-deck) uses MPL-2.0 for Deck code and modifications. Earlier releases and third-party components retain their original terms.
- [Appine upstream source, Cargo lock and build scripts](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a), AGPL-3.0-or-later. The public JNI binding is in appine/src/main/java/io/github/mthli/appine. No local changes to Appine native code.
- [Debian sources](https://sources.debian.org/) and the guest's `dpkg-query -W` output identify installed releases. Each package's copyright file is under `/usr/share/doc/`.
- [Node.js source](https://github.com/nodejs/node/tree/v26.15.0) and [upstream download checksums](https://nodejs.org/dist/v26.15.0/SHASUMS256.txt).
