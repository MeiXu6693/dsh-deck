# Using Deck from a computer

[简体中文](computer.md) | English

| Goal | Entry point |
| --- | --- |
| Install the APK | [Installation guide](install-with-agent.en.md) |
| Control an app from DSH on the phone | [Phone setup](setup-guide.en.md). No desktop CLI is required. |
| Check the phone task API or submit tasks from a script | [CLI installation](computer-install.en.md) and [CLI use](cli.en.md) |
| Connect a client that speaks MCP | [MCP connection](mcp.en.md) |

The CLI and MCP share Android’s remote task service. It has its own task IDs and execution path, separate from the conversations, workspaces and model settings in DSH Web. A successful connection checks access to the service. Verify actual execution in a development environment configured for this task path.

## Task desk (`deck ui`)

After connecting the CLI, run `deck ui` to open a task page on the computer’s loopback interface. Keep the link in your own browser. Its fragment contains a session credential. Stop the command to end the local server. Check or cancel phone tasks separately, since they may still be running.

[User guide](README.en.md) · [Development Status](dev/development-status.md)
