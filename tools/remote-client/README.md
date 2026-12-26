# Bundled Remote client

The Android client serves two immutable assets from a dedicated WebView origin. Only the packaged main frame gets the AndroidX message port. OAuth uses the system browser or a locally drawn code. No hosted Web page, general-purpose HTTP proxy, local runtime or npm installation is required on the phone.

The app uses the upstream RemoteServerApi, AdaptiveTransport, ClientSecureTransport, RemoteClientCore, HarnessAlphaClient and plugin stream implementation from [DSH Remote](https://github.com/liguobao/ds-harness-remote/tree/a3f2a262342fc2773c0026d7d2f78265effb84fc). The small browser adapter supplies Web Crypto randomness for upstream UUIDs. Keep the dependency checkout clean and separate from the application repository.

On the designated build machine, use a clean checkout of the revision above with no installed dependencies in that checkout. In this directory run:

```sh
npm ci --ignore-scripts --include=dev
REMOTE_SOURCE=/absolute/path/to/ds-harness-remote npm run build
```

Review the resulting app.js and licenses.txt under app/src/main/assets/remote with the source changes. The Android build consumes these two files and index.html directly. Only the generated app code and notices belong in assets. Do not copy package directories, caches or credentials there.
