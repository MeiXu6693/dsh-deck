export const name = 'deck-sandbox-context'
export const inject = ['systemPrompt', 'sandboxPolicy']

export function apply(ctx) {
  ctx.systemPrompt.context({
    name: 'deck-sandbox',
    order: 20,
    text({ agent }) {
      if (!agent?.session) return ''
      const policy = ctx.sandboxPolicy.resolve({ session: agent.session })
      return [
        '## Android 沙箱',
        `- 会话工作区 ${JSON.stringify(policy.workspaceRoot)}，权限 ${policy.mode}。文件工具与 Bash 使用同一条绝对路径。`,
        '- Bash 和交互终端使用 Appine 首次配置时下载的 Debian 13 (glibc, arm64, Node 26 ABI 147)。所有入口共用同一个 guest store；联网由 Deck 的沙箱网络开关控制。',
        '- 需要新包时用前台 bash 执行 `apt-get install 包名`，同时提供 sandbox_permissions="danger-full-access" 和说明具体原因的 justification。只授予这次安装。',
        '- 另一个已有工作目录可用绝对 workdir 指定。越界写入需同样的单次审批。导出文件用 write 指定 /sdcard/Download/文件名，或在 Bash 的 justification 最后一行注明 target=/sdcard/Download/文件名。',
        '- 下载目录通过 MediaStore 导出新文件。共享存储可能不支持符号链接和 chmod，仓库请放在应用内工作区。用户拒绝后停止操作。',
        '- 登录 GitHub 请在交互终端运行 `gh auth login`，不要把凭据写进命令、仓库或聊天记录。',
      ].join('\n')
    },
  })
}
