# Bundled Remote client

The Android client serves two immutable assets from a dedicated WebView origin. Only the packaged main frame gets the AndroidX message port. Deck renders sign-in, the login code, the shared phone helper guide and the host list with its native Compose components. The packaged script uses the upstream APIs and supplies a locally generated image for browser or QR authorization. Each screen returns at most one action through the main-frame port. Replacing a screen invalidates its pending result. This controller stays hidden. After confirmation the host supplies its complete DSH Web page in a separate WebView. Polling checks the activity lifecycle. Returning to the chooser is handled by Android.

The [upstream Web handoff](https://github.com/liguobao/ds-harness-remote/blob/a3f2a262342fc2773c0026d7d2f78265effb84fc/docs/dsh-web-client.zh.md) requires `dsh.web.v1`. Request `dsh.web.open` without a port. Redeem the grant through a same-origin form POST to `/__remote/session`. Never put the grant in a URL or log. The HTTPS Worker terminates TLS and can see page traffic. Only the control and plugin streams use the upstream end-to-end secure transport. The app offers no LAN fallback. Destroy the per-connection profile and request `dsh.web.close` when leaving. Never expose the controller port or the local native bridge to this page.

The local and remote renderers share ShellPage and EdgeGestureHost. The hosted page may report horizontal gesture ownership or the current composer and request a native settings or location sheet. The packaged client uses RemoteTypertGateway to check the Android Use inventory after connecting. Only the native update action may submit a version change for the installed bundle, following confirmation. The gateway has no first-install operation. Missing plugins, unsupported updates and unverifiable results point back to DSH Plugins on the host.

Camera2 supplies local preview frames to the existing ZXing dependency. The app accepts the official origin and both QR formats in the [upstream device pairing contract](https://github.com/liguobao/ds-harness-remote/blob/a3f2a262342fc2773c0026d7d2f78265effb84fc/docs/device-pairing-v1.md). It imports upstream creation and status schemas. The mobile proof uses the browser versions of the same primitives as the upstream client. The Android API allowlist supports resolution, claim, mobile status and mobile cancellation only. The user confirms binding on the computer. Pairing does not replace the upstream encrypted session or grant phone access. No local runtime or npm installation is required on the phone.

The app uses the upstream RemoteServerApi, AdaptiveTransport, ClientSecureTransport, RemoteClientCore and plugin stream implementation from [DSH Remote](https://github.com/liguobao/ds-harness-remote/tree/a3f2a262342fc2773c0026d7d2f78265effb84fc). The small browser adapter supplies Web Crypto randomness for upstream UUIDs. Keep the dependency checkout clean and separate from the application repository.

On the designated build machine, use a clean checkout of the revision above with no installed dependencies in that checkout. In this directory run:

```sh
npm ci --ignore-scripts --include=dev
REMOTE_SOURCE=/absolute/path/to/ds-harness-remote npm run build
```

Review the resulting app.js and licenses.txt under app/src/main/assets/remote with the source changes. The Android build consumes these two files and index.html directly. Only the generated app code and notices belong in assets. Do not copy package directories, caches or credentials there.

The location sheet uses the upstream device directory. Renaming calls RemoteServerApi.renameAccountDevice on the owner's account. Only a single name field on the HTTPS account device route is accepted. Scanning another computer reuses the current mobile identity. A separate confirmation and fresh identity check are required to switch.

For a registry install, versions of DSH exposing the new update field can use the host Web plugin manager through the signed-in page. Android sends the approved version pair as a single reply on DeckRemoteSettings. The page cannot choose a package or trigger a native update. The packaged controller rechecks the inventory after execution. A denial is never retried through another interface. Older Remote installations can use the upstream updateBundle route when the host explicitly lists the bundle as updatable.

Run `node --test policy.test.mjs` on the build host to exercise the bundle version policy and host identity checks. The presence of an upstream release tag is never used to enable phone control. The gateway must advertise `plugin.stream.v1`, and the bridge must acknowledge the session after checking the local service. The Web grant remains independent.

The packaged client serializes writes to Android Keystore-backed storage. Only the verified host and membership can restore a conversation reference. Host selection and cold start require a risk prompt. A temporary loss keeps the selected host and this process's consent for the same host identity, membership and conversation. Each attempt acquires a new transport and Web grant. Phone tools require a new capability acknowledgement. No pending input, message, tool call or approval is replayed. Waiting for an offline host has no attempt limit. Refused access and identity changes stop recovery. The host WebView has a separate document-scoped download port. It can supply bytes only for a native save operation. It cannot request local file reads or access the packaged client.
