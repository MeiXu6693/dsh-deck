# Computer CLI: install, update and remove

[简体中文](computer-install.md) · [Connection and task commands](cli.en.md) · [MCP configuration](mcp.en.md)

Choose a computer connection in [Use DSH Deck from a computer](computer.en.md). This guide covers the CLI. For an MCP client, see the [MCP guide](mcp.en.md).

Agents wanting a fixed shortest path: see the [agent quick path](agent-quickstart.en.md).

## Before you start

- To submit tasks from a terminal or script, install the [CLI](#cli-install), which gives you the `deck` command.

On the phone: install the APK ([Releases](https://github.com/MeiXu6693/dsh-deck/releases/latest)), open DSH Deck once and add a model. **If DSH Deck only needs to chat, browse the web and work with files, you can skip accessibility and the phone helper, and Android 11 works**; only phone app control needs the phone-control setup in the [setup guide](setup-guide.en.md) (Android 12+). Installing or updating the computer tools does not install or update the APK on the phone.

Below, `<tag>` means the version tag of the [latest release](https://github.com/MeiXu6693/dsh-deck/releases/latest) (the `v0.1.x` in its title). Keep the computer tools and the phone APK on the same version where you can.

## CLI: install

Requires Python 3.10+, Git and pipx; ADB connections also need Android platform-tools. Install:

```bash
pipx install 'git+https://github.com/MeiXu6693/dsh-deck.git@<tag>#subdirectory=companions/deck'
deck --version
```

The pipx package is `deck-phone-cli` and the command is `deck`. The CLI has its own version number, separate from the APK's. With a repository checkout you can also run `pipx install ./companions/deck` from the repository root, or skip installing and run `python3 companions/deck/scripts/deck_cli.py` directly (`py -3` on Windows).

## CLI: update, roll back and remove

To update, use the new `<tag>`; to roll back, use the previous one; `--force` replaces the installed copy:

```bash
pipx install --force 'git+https://github.com/MeiXu6693/dsh-deck.git@<tag>#subdirectory=companions/deck'
```

`pipx upgrade` does not move to another tag; use the command above to change versions. To remove:

```bash
pipx uninstall deck-phone-cli
```

## After installing: check the connection

Over USB or connected wireless ADB:

```bash
deck devices --json
deck connect --device SERIAL --json
deck doctor --device SERIAL --json
```

Directly over Wi-Fi / a private network (first turn on network access in Settings › Connect a computer on the phone):

```bash
deck --url http://PHONE:8765 --token-file /path/to/private-token-file doctor --json
```

**A successful `connect` or `doctor` does not mean a task gets done.** They only show that the API is reachable and device state is readable; `doctor` reports the model configuration as unverified. To verify a real task, submit a simple one with `deck task run`, then use `deck task wait` until it reports `done` and check the result; see [Task commands](cli.en.md#tasks).

| Symptom | What to do |
| --- | --- |
| `incompatible_api` | The APK on the phone is too old. The message names the phone version and the missing capability: update the APK, or rerun without the gated option (for example `--request-id`; the task still runs, only recovery after a lost receipt is unavailable). |
| `stale_connection` | The phone has rebooted; run `connect` again. |
| `device_selection` | More than one phone is online; find the serial with `deck devices` and add `--device SERIAL`. |
| `connection_info` | DSH Deck's connection information could not be read (the phone is locked, DSH Deck hasn't been opened yet, and so on): unlock the phone, open DSH Deck once, then run `connect` again. |
| `adb` / `adb_unavailable` | Make sure adb is on PATH and the phone shows as `device` in `adb devices`, open DSH Deck once on the phone, then run `connect` again. |
Removing the computer tools does not delete phone data or turn off computer access on the phone. To stop remote access, turn off the relevant switch in Settings › Connect a computer on the phone.
