# Accessing the remote task service over MCP

[简体中文](mcp.md) | English

The [remote task service](computer.en.md) accepts Streamable HTTP clients. It runs separately from DSH Computer Use and DSH’s external MCP plugins. For scripted task submission, the [CLI](cli.en.md) is enough.

## Connect an authorized development device

1. Verify the device and app package and obtain the owner’s permission to start the service. Open the target app once, then follow [CLI connection](cli.en.md). The phone writes [connection details](../core/src/main/kotlin/com/meixu6693/dshdeck/core/mcp/McpUsb.kt) for this boot.
2. On a trusted computer, read `mcp-usb.json` from the app’s external files directory. It contains an access token. Keep it in a protected local client and out of conversations, logs and tickets.
3. Forward a free local port to the reported port on the selected device. Set the client’s Streamable HTTP endpoint to `/mcp` at the local forwarded port. Configure the indicated authorization header in the client’s credential settings.
4. Initialize MCP and list the tools. Review their live descriptions, permissions and parameters. Test connectivity without submitting a task. See the [protocol implementation](../core/src/main/kotlin/com/meixu6693/dshdeck/core/mcp/McpRpc.kt).
5. Remove that forward, close computer access on the phone and clear unused client credentials when done. Recheck connection details after restarting the device or reopening access.

For development environments with a network or relay configuration, check listening scope, authorization and transport protection separately. Keep the task endpoint off the public internet.
