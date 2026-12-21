# Security policy

## Reporting a vulnerability

Please do **not** open a public issue for a security problem. Use GitHub's
private vulnerability reporting on this repository
(Security → Report a vulnerability), or contact the maintainer
[@MeiXu6693](https://github.com/MeiXu6693) directly.

Include the affected version, the Android version and device, the steps to
reproduce, and the impact you observed. We aim to acknowledge reports within
7 days and to ship a fix or mitigation in the next release.

## Scope

DSH Deck can drive the phone's UI, run a bundled Linux sandbox, and talk to
model providers and MCP servers. Treat model output, web pages, app content
and third-party MCP tools as untrusted input. The app asks for confirmation
before irreversible actions, but that is a safety net, not a security boundary.

Reports that are especially useful:

- escaping the sandbox or reading data outside the granted folders
- exposing API keys, tokens or session transcripts
- bypassing the confirmation gate for destructive actions
- remote code execution through an MCP server, plugin or web page

## Secrets

Never paste API keys, tokens, session transcripts or personal data into an
issue. The app stores provider keys encrypted on the device; diagnostics
exported from the app redact known secrets, but review anything before posting.

## Supported versions

Only the latest published release receives security fixes.
