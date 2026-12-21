# Contributing to Deck

[简体中文](CONTRIBUTING.zh-CN.md) · [Design principles](../docs/dev/architecture.md) · [Development Status](../docs/dev/development-status.md)

## Report a problem

Include the device's Android version, the Deck build, the DSH channel and the shortest steps to reproduce. Explain what you expected and what happened. Remove account details, session content, addresses and credentials from any evidence.

## Change the code

Start from `main`. Read the [repository guidelines](../AGENTS.md) and [delivery requirements](../docs/dev/delivery.md). Identify the component that owns the behavior and add a regression test at its public boundary. Keep DSH presets, tool discovery, approvals and session management in DSH.

Use [the same verification targets as CI](../docs/dev/README.en.md). A change to installation or Android Use should exercise the real Web profile in a disposable directory. Distinguish an APK build from a device run. Obtain explicit authorization for any device, account or publishing operation.

## Contribute knowledge or documentation

[App and site knowledge](../core/src/main/resources/knowledge) and [skills](../core/src/main/resources/skills) can be contributed independently. Follow the [knowledge format](../docs/dev/knowledge-format.en.md). Use public examples that other people can reproduce.

Link to the code or manifest for changing data. Update instructions when the user workflow changes. Keep capability gaps on the status page. The [localization tools](../tools/i18n/README.md) check translation keys.

## Submit

Describe the behavior change, tests run, limitations and any data migration or recovery implications. Send fixes to the component's own repository. Release maintainers follow the [release procedure](../docs/dev/release.md).
