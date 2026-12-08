// Deck 沙箱的环境说明，作为系统提示里的动态上下文注入。
// 只描述事实（Alpine、工作区、装包方式），不暴露底层通道。
export const name = 'deck-sandbox-context'
export const inject = ['systemPrompt']

const TEXT = [
  '## 沙箱环境',
  '- 命令在 Alpine Linux（musl / aarch64）里执行，shell 是 bash。',
  '- /workspace 是当前工作区；其余路径属于容器本身，不要假设主机文件可见。',
  '- 需要新工具时直接用 `apk add <包>`（也可以 `deck-sandbox install <包>`），装好的包会保留。',
  '- `deck-sandbox info` 查看镜像版本与已装包数；`deck-sandbox list` 查看常见可装工具。',
  '- 网络是否可用由用户在设置里决定；apk/npm 都受同一个开关控制。',
].join('\n')

export function apply(ctx) {
  const register = ctx.systemPrompt?.context?.bind(ctx.systemPrompt)
  if (!register) return
  const dispose = register({ name: 'deck-sandbox', order: 20, text: TEXT })
  ctx.on('dispose', () => dispose?.())
}