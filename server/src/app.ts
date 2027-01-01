import { getConnInfo } from '@hono/node-server/conninfo'
import { Hono, type Context } from 'hono'
import { bodyLimit } from 'hono/body-limit'
import { streamSSE } from 'hono/streaming'
import type { Claude, Screen, Turn } from './claude.ts'
import type { Config } from './config.ts'
import type { SendCode } from './mail.ts'
import { PAGE } from './page.ts'
import { canonicalEmail, type Store, type User } from './store.ts'
import { addWebApp } from './web.ts'

/** Allows `max` hits per key in each window. Kept in memory: this server runs as one process. */
class Throttle {
  private hits = new Map<string, { count: number; resets: number }>()
  private max: number
  private windowMs: number

  constructor(max: number, windowMs: number) {
    this.max = max
    this.windowMs = windowMs
  }

  allow(key: string): boolean {
    const now = Date.now()
    if (this.hits.size > 10_000) for (const [k, v] of this.hits) if (v.resets <= now) this.hits.delete(k)
    const entry = this.hits.get(key)
    if (!entry || entry.resets <= now) {
      this.hits.set(key, { count: 1, resets: now + this.windowMs })
      return true
    }
    return ++entry.count <= this.max
  }
}

const HOUR = 3_600_000

export function createApp(config: Config, store: Store, claude: Claude, sendCode: SendCode) {
  const app = new Hono()
  const limits = { free: config.freeQuestions, paid: config.planQuestions }
  const devicesPerIp = new Throttle(30, HOUR)
  const pollsPerIp = new Throttle(2000, HOUR)
  const emailsPerIp = new Throttle(10, HOUR)
  const emailsPerAddress = new Throttle(5, HOUR)
  const emailsTotal = new Throttle(500, HOUR)
  const checksPerIp = new Throttle(40, HOUR)
  const busy = new Set<string>()

  const ip = (c: Context) => {
    const forwarded = config.trustProxy ? c.req.header('x-forwarded-for')?.split(',').at(-1)?.trim() : undefined
    return forwarded || getConnInfo(c).remote.address || 'unknown'
  }
  const fail = (c: Context, status: 400 | 401 | 402 | 409 | 413 | 429 | 502 | 503, error: string) => c.json({ error }, status)
  const body = async (c: Context): Promise<Record<string, unknown>> => {
    const value: unknown = await c.req.json().catch(() => null)
    return value && typeof value === 'object' ? value as Record<string, unknown> : {}
  }
  const text = (value: unknown) => typeof value === 'string' ? value : ''
  const session = (c: Context) => c.req.header('authorization')?.match(/^Bearer (\S+)$/)?.[1] ?? ''
  const account = (user: User) => ({ email: user.email, ...store.quota(user, limits) })

  app.use(bodyLimit({ maxSize: 512 * 1024, onError: c => fail(c, 413, 'That chat is too long. Start a new one to carry on.') }))
  app.onError((error, c) => {
    console.error(error)
    return c.json({ error: 'Something went wrong. Try again.' }, 500)
  })
  app.get('/health', c => c.text('ok'))
  addWebApp(app)

  // ---- Signing in: the TV shows a code, and a phone approves it by email ----

  app.post('/v1/device', c => {
    if (!devicesPerIp.allow(ip(c))) return fail(c, 429, 'Too many tries. Wait an hour, then try again.')
    const { secret, code } = store.startDevice()
    return c.json({ secret, code, url: `${config.publicUrl}/link?code=${code}` })
  })

  app.post('/v1/device/claim', async c => {
    if (!pollsPerIp.allow(ip(c))) return fail(c, 429, 'Too many tries. Wait a while, then try again.')
    return c.json(store.claimDevice(text((await body(c)).secret)))
  })

  app.get('/link', c => {
    c.header('content-security-policy', "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'")
    c.header('referrer-policy', 'no-referrer')
    c.header('cache-control', 'no-store')
    return c.html(PAGE)
  })

  app.post('/link/email', async c => {
    const input = await body(c)
    const typed = text(input.email).trim()
    const email = canonicalEmail(typed)
    const code = text(input.code)
    if (!email) return fail(c, 400, 'That email address doesn’t look right.')
    if (!checksPerIp.allow(ip(c))) return fail(c, 429, 'Too many tries. Wait an hour, then try again.')
    if (!store.deviceWaiting(code)) return fail(c, 400, 'This code has expired. Scan the new one on your TV.')
    if (!emailsPerIp.allow(ip(c)) || !emailsPerAddress.allow(email) || !emailsTotal.allow('all')) {
      return fail(c, 429, 'Too many codes sent. Wait an hour, then try again.')
    }
    const { id, digits } = store.startLogin(email, code)
    try {
      await sendCode(typed, digits)
    } catch (error) {
      console.error('Could not send a sign-in code', error)
      return fail(c, 502, 'The email couldn’t be sent. Try again in a minute.')
    }
    return c.json({ login: id })
  })

  app.post('/link/verify', async c => {
    if (!checksPerIp.allow(ip(c))) return fail(c, 429, 'Too many tries. Wait an hour, then try again.')
    const input = await body(c)
    const result = store.finishLogin(text(input.login), text(input.digits))
    if (result === 'wrong') return fail(c, 400, 'That code isn’t right. Check the email and try again.')
    if (result === 'expired') return fail(c, 400, 'That code has expired. Scan the QR code on your TV again.')
    return c.json({ ok: true })
  })

  // ---- Account ----

  const signedOut = (c: Context) => fail(c, 401, 'You’ve been signed out. Sign in again in Settings.')

  app.get('/v1/account', c => {
    const user = store.userFor(session(c))
    return user ? c.json(account(user)) : signedOut(c)
  })
  app.delete('/v1/session', c => {
    store.signOut(session(c))
    return c.json({ ok: true })
  })
  app.delete('/v1/account', c => {
    const user = store.userFor(session(c))
    if (!user) return signedOut(c)
    store.deleteUser(user)
    return c.json({ ok: true })
  })

  // ---- Asking ----

  app.post('/v1/ask', async c => {
    const user = store.userFor(session(c))
    if (!user) return signedOut(c)
    const input = await body(c)
    const turns = parseTurns(input.turns)
    const screen: Screen = input.screen === 'web' ? 'web' : 'tv'
    if (!turns) return fail(c, 400, 'That question couldn’t be read. Start a new chat and try again.')
    if (turns.reduce((n, t) => n + t.text.length, 0) > config.maxChatChars) {
      return fail(c, 413, 'This chat has grown too long. Start a new one to carry on.')
    }
    if (store.spentToday() >= config.dailyCapUsd * 1e6) return fail(c, 503, 'Couchside is very busy today. Please try again tomorrow.')
    if (busy.has(user.id)) return fail(c, 409, 'Another question is still being answered on this account.')
    const place = store.reserve(user, limits)
    if (!place) {
      return fail(c, 402, user.plan_until > Date.now()
        ? 'You’ve used all your questions for this month.'
        : 'You’ve used all your free questions.')
    }

    busy.add(user.id)
    return streamSSE(c, async stream => {
      const abort = new AbortController()
      stream.onAbort(() => abort.abort())
      // Comment lines keep proxies from closing the connection while Claude thinks.
      const heartbeat = setInterval(() => { stream.write(': waiting\n\n').catch(() => {}) }, 15_000)
      let answered = false
      const send = (event: string, data: unknown) => stream.writeSSE({ event, data: JSON.stringify(data) })
      try {
        const outcome = await claude.answer(user.id, turns, screen, abort.signal, delta => {
          answered = true
          send('text', { text: delta }).catch(() => {})
        }, micros => store.addSpend(micros))
        // A question only counts if Claude answered it, or if the viewer stopped it part-way.
        if (outcome.kind === 'failed' && !answered && !abort.signal.aborted) place.undo()
        if (outcome.kind === 'done') await send('done', { note: outcome.note, left: store.quota(user, limits).left })
        else await send('error', { message: outcome.message })
      } finally {
        clearInterval(heartbeat)
        busy.delete(user.id)
      }
    })
  })

  return app
}

/** Accepts only alternating turns that start and end with the user. */
function parseTurns(value: unknown): Turn[] | null {
  if (!Array.isArray(value) || value.length % 2 === 0 || value.length > 400) return null
  const turns: Turn[] = []
  for (const [i, item] of value.entries()) {
    const role = i % 2 ? 'assistant' : 'user'
    if (item?.role !== role || typeof item.text !== 'string' || !item.text.trim()) return null
    turns.push({ role, text: item.text })
  }
  return turns
}
