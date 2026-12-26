export const name = 'deck-sandbox-context'
export const inject = ['systemPrompt', 'sandboxPolicy']

export function apply(ctx) {
  ctx.systemPrompt.context({
    name: 'deck-sandbox',
    order: 20,
    text({ agent }) {
      if (!agent?.session) return ''
      const policy = ctx.sandboxPolicy.resolve({ session: agent.session })
      const template = '__DECK_PROMPT_web__'
      return template.replace(/{{(workspace|policy)}}/g, (_, field) =>
        field === 'workspace' ? JSON.stringify(policy.workspaceRoot) : policy.mode)
    },
  })
}
