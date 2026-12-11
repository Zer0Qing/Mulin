# Use an ACP Agent on a paired computer

Install and sign in to a trusted ACP v1 Agent on the computer using its own setup instructions. Update the Mulin node, then create `acp-agent.json` in its data directory, which defaults to `~/.muse-node`.

```json
{
  "executable": "/absolute/path/to/installed-acp-agent",
  "args": ["--acp"],
  "workingDirectory": "."
}
```

Use the actual ACP arguments required by your Agent. The working directory must exist inside the Mulin workspace. Keep authentication on the computer. The same paired SSH or TLS connection is used for the ACP controls. Running the Agent uses the computer account’s permissions.

In an existing Agent chat, open the workbench and choose **Computer Agent** on the paired computer card. Connect, enter a task, and confirm **Send task**. Follow-up tasks use the same ACP session. **Cancel task** asks the Agent to stop. **Save to original chat** saves a completed answer in the chat that opened the session.

The phone can reopen and query a live session during its 15-minute idle window. If a submission loses its response, retrying the same task uses its original ID. **End session** stops the computer process. A node restart closes active ACP sessions.

Mulin declines Agent requests for phone permissions and does not advertise phone file or terminal access. To stop accepting new ACP connections, remove the local configuration. End any existing sessions separately.
