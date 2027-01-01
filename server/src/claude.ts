import Anthropic from '@anthropic-ai/sdk'
import type { Config } from './config.ts'

export type Turn = { role: 'user' | 'assistant'; text: string }
export type Outcome = { kind: 'done'; note: string | null } | { kind: 'failed'; message: string }

export type Screen = 'tv' | 'web'

const SETTING: Record<Screen, string> = {
  tv: 'You are answering in a TV app. People read your answers from a sofa several metres away, and sometimes have them read aloud, often with others in the room. Avoid long code blocks. They type with a remote or dictate, so expect brief or misheard wording.',
  web: 'You are answering in an app that people use on phones and computers.',
}
const STYLE = `Lead with the answer, keep paragraphs short, and prefer a few sentences or a short list unless they ask for depth. Don't use tables, which the app can't display. You can't search the web here; if an answer depends on recent events, say that it may be out of date.`

export class Claude {
  private client: Anthropic
  private config: Config

  constructor(config: Config, client = new Anthropic()) {
    this.client = client
    this.config = config
  }

  /** Streams an answer to onText and reports what it cost, in millionths of a dollar, exactly once. */
  async answer(userId: string, turns: Turn[], screen: Screen, signal: AbortSignal, onText: (text: string) => void, onCost: (micros: number) => void): Promise<Outcome> {
    const { inputPrice, outputPrice, maxTokens, model } = this.config
    // Dollars per million tokens is the same number as millionths of a dollar per token.
    const cost = (u: Anthropic.Usage) =>
      (u.input_tokens + (u.cache_creation_input_tokens ?? 0) * 1.25 + (u.cache_read_input_tokens ?? 0) * 0.1) * inputPrice + u.output_tokens * outputPrice
    const today = new Date().toLocaleDateString('en-GB', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' })
    const stream = this.client.messages.stream({
      model,
      max_tokens: maxTokens,
      system: `${SETTING[screen]} ${STYLE} Today is ${today}.`,
      output_config: { effort: 'low' },
      metadata: { user_id: userId },
      messages: turns.map(t => ({ role: t.role, content: t.text })),
    }, { signal })
    stream.on('text', onText)
    try {
      const message = await stream.finalMessage()
      onCost(cost(message.usage))
      if (message.stop_reason === 'refusal') return { kind: 'failed', message: 'Claude declined to answer that. Try asking it a different way.' }
      if (message.stop_reason === 'end_turn') return { kind: 'done', note: null }
      return { kind: 'done', note: 'The answer was cut short. Ask Claude to continue.' }
    } catch (error) {
      // A stream that broke after starting is still billed, but never says how much. Assume the most it could be.
      const partial = stream.currentMessage
      if (partial) onCost(cost({ ...partial.usage, output_tokens: maxTokens }))
      if (error instanceof Anthropic.APIUserAbortError) return { kind: 'failed', message: 'Stopped.' }
      if (error instanceof Anthropic.APIError) console.error(`Claude API error ${error.status ?? ''} ${error.requestID ?? ''} ${error.name}: ${error.message}`)
      else console.error('Unexpected error while answering', error)
      return { kind: 'failed', message: 'Claude is busy right now. Try again in a moment.' }
    }
  }
}
