# Agent quick path

[简体中文](agent-quickstart.md) | English

For AI agents on a computer: follow these fixed steps to install DSH Deck and connect the phone, without weighing options. Full details: [Install](computer-install.en.md) and [CLI](cli.en.md).

## 1. Resolve the latest release tag

```sh
curl -s https://api.github.com/repos/MeiXu6693/dsh-deck/releases/latest   # read tag_name
```

```powershell
(Invoke-RestMethod https://api.github.com/repos/MeiXu6693/dsh-deck/releases/latest).tag_name
```

Below, `<tag>` is that value (e.g. `v0.1.31`).

## 2. Install the CLI

Requires Python 3.10+, Git and pipx.

```sh
pipx install 'git+https://github.com/MeiXu6693/dsh-deck.git@<tag>#subdirectory=companions/deck'
deck --version
```

## 3. Connect

Use the connection method the user picked on the phone (Settings › Connect a computer). The agent cannot see the phone: if the user has not said which one, ask once; do not guess.

1. USB: use authorized ADB.
   ```sh
   deck devices --json
   deck connect --device SERIAL --json
   ```
   With more than one phone online, ask the user which one and keep using it.
2. Wi-Fi / private VPN: use the HTTP address and token file path the user gives you (read the token from the file only; never show it):
   ```sh
   deck --url http://PHONE:8765 --token-file /path/to/token doctor --json
   ```

State `unauthorized`: ask the user to allow USB debugging on the phone. `offline`: ask them to replug the cable. Connection information unreadable (`connection_info`): ask them to unlock the phone and open DSH Deck once, then run `connect` again.

## Export a run record

If a task is stuck or the result looks wrong, pull the redacted record (the same events as the phone's process view, without screenshot files) and line it up with `task status`:

```sh
deck task export TASK_OR_RUN_ID --json
```

The header states `task_id`, `conversation_id` and run_id. `partial: true` means it is still in progress. An unknown id is an explicit error, not an empty record.

## Notes

- Do not submit phone tasks; never print or echo the token.
- A successful `connect` / `doctor` only proves connectivity, not that a task will succeed.
