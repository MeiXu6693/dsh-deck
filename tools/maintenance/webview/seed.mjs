// Loaded only by the temporary DSH Web profile. Append completed history,
// never submit a prompt, configure a provider or start an agent turn.
import { createAssistantMessage, createUserMessage } from '@deepseek-ai/dsh-llm/message'
import { writeFile } from 'node:fs/promises'
import { join } from 'node:path'

export const name = 'deck-webview-fixture'
export const inject = ['workspaceRegistry', 'sessionController', 'sessions']

export async function apply(ctx) {
  const { id: workspaceId } = await ctx.workspaceRegistry.create(process.cwd(), 'WebView')
  const { sessionId } = await ctx.sessionController.create({ workspaceId })
  await ctx.sessionController.rename({ sessionId, title: 'Deck fixture' })
  const log = ctx.sessions.get(sessionId)
  const step = { turn: 1, step: 1 }
  log.append('turn/start', { turn: 1 })
  log.append('step/start', step)
  log.append('user/message', createUserMessage({
    source: { kind: 'user' }, content: [{ type: 'text', text: 'Fixture question' }],
  }), { surfaceOp: 'append' })
  log.append('assistant/message', {
    ...step, stream: [],
    message: createAssistantMessage({
      source: { provider: 'fixture', model: 'offline' },
      content: [{ type: 'text', text: 'Fixture answer\n\n[Preview fixture](sample.md#L1)' }],
    }),
  }, { surfaceOp: 'append' })
  log.append('step/end', step)
  log.append('turn/end', { turn: 1, reason: { kind: 'completed' } })
  await ctx.sessions.flush(log)
  await writeFile(join(process.env.DSH_HOME, 'seeded'), '')
}
