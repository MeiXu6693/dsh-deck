# Bundled Remote client

The Android client serves two immutable assets from a dedicated WebView origin. Only the packaged main frame gets the AndroidX message port. Deck renders sign-in, the login code, the shared phone helper guide and the host list with its native Compose components. The packaged script uses the upstream APIs and supplies a locally generated image for browser or QR authorization. Each screen returns at most one action through the main-frame port. Replacing a screen invalidates its pending result. The WebView stays alive behind these screens and becomes visible for chat. OAuth polling checks the activity lifecycle because the WebView is hidden during sign-in. No hosted Web page, general-purpose HTTP proxy, local runtime or npm installation is required on the phone.

The app uses the upstream RemoteServerApi, AdaptiveTransport, ClientSecureTransport, RemoteClientCore, HarnessAlphaClient and plugin stream implementation from [DSH Remote](https://github.com/liguobao/ds-harness-remote/tree/a3f2a262342fc2773c0026d7d2f78265effb84fc). The small browser adapter supplies Web Crypto randomness for upstream UUIDs. Keep the dependency checkout clean and separate from the application repository.

On the designated build machine, use a clean checkout of the revision above with no installed dependencies in that checkout. In this directory run:

```sh
npm ci --ignore-scripts --include=dev
REMOTE_SOURCE=/absolute/path/to/ds-harness-remote npm run build
```

Review the resulting app.js and licenses.txt under app/src/main/assets/remote with the source changes. The Android build consumes these two files and index.html directly. Only the generated app code and notices belong in assets. Do not copy package directories, caches or credentials there.
