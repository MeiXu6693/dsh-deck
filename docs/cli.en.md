# Remote task CLI

[简体中文](cli.md) | English

Start with [CLI installation](computer-install.en.md). For current options, use `deck --help`, `deck task --help` and the relevant subcommand’s `--help`. See the [command entry point](../companions/deck/scripts/deck_cli.py) and [phone task API](../core/src/main/kotlin/com/meixu6693/dshdeck/core/remote/RemoteTaskApi.kt).

## Connect

Use an authorized debugging connection with the device owner’s permission to start the remote task service. Open the intended app build on the phone first. Replace `SERIAL` with the verified device identifier. For side-by-side builds, pass the same `--package` to each command.

```sh
deck devices --json
deck connect --device SERIAL --json
deck doctor --device SERIAL --json
```

`connect` starts the required phone services. `doctor` inspects their state. The CLI manages temporary port forwarding. Exiting the command leaves the phone service running. For an existing protected development endpoint, use `--url` with the task API base and `--token-file`. Keep tokens out of command lines, URLs and logs.

## Tasks

Check the target, task contents and permissions before submitting. To recover from a lost response, generate and save a lowercase UUID as the request ID in advance.

```sh
deck --device SERIAL task run --goal-file task.txt --request-id UUID --json
deck --device SERIAL task status TASK_ID --json
deck --device SERIAL task wait TASK_ID --json
```

- If the receipt is lost, query the original task by request ID. A timeout ends that wait only. Check status before intervening.
- `answer` replies to a question. `steer` adds instructions to a running task. Receipt does not guarantee execution. Handle approvals and manual control on the phone.
- `cancel` requests cancellation. Confirm the canceled state before reporting success.
- Supply essential files with `--attach`. Use `task download` with task and file IDs and a new output path. Review exported `task export` records before sharing.

See the [developer guide](dev/README.en.md) for verification.
