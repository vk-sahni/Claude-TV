import Anthropic from '@anthropic-ai/sdk'
import { serve } from '@hono/node-server'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { after, before, beforeEach, test } from 'node:test'
import { createApp } from '../src/app.ts'
import { Claude } from '../src/claude.ts'
import { loadConfig, type Config } from '../src/config.ts'
import { canonicalEmail, Store } from '../src/store.ts'

// A stand-in for the Claude API. `mode` decides how it behaves.
let mode: 'ok' | 'down' | 'refuse' | 'hang' = 'ok'
let lastRequest: any
const fake = createServer((req, res) => {
  let raw = ''
  req.on('data', d => raw += d).on('end', () => {
    lastRequest = JSON.parse(raw)
    if (mode === 'down') return res.writeHead(400, { 'content-type': 'application/json' }).end('{"type":"error","error":{"type":"invalid_request_error","message":"no"}}')
    res.writeHead(200, { 'content-type': 'text/event-stream' })
    const e = (type: string, data = {}) => res.write(`event: ${type}\ndata: ${JSON.stringify({ type, ...data })}\n\n`)
    e('message_start', { message: { id: 'm', type: 'message', role: 'assistant', model: 'x', content: [], stop_reason: null, stop_sequence: null, usage: { input_tokens: 1000, output_tokens: 1 } } })
    if (mode !== 'refuse') {
      e('content_block_start', { index: 0, content_block: { type: 'text', text: '' } })
      for (const text of ['Hello', ' there']) e('content_block_delta', { index: 0, delta: { type: 'text_delta', text } })
      if (mode === 'hang') return
      e('content_block_stop', { index: 0 })
    }
    e('message_delta', { delta: { stop_reason: mode === 'refuse' ? 'refusal' : 'end_turn', stop_sequence: null }, usage: { output_tokens: 200 } })
    e('message_stop')
    res.end()
  })
})

let config: Config, store: Store, url: string, now: number, codes: string[], server: ReturnType<typeof serve> | undefined

before(() => new Promise<void>(done => fake.listen(0, '127.0.0.1', done)))
after(() => { server?.close(); fake.closeAllConnections(); fake.close() })

async function start(env: Record<string, string> = {}) {
  server?.close()
  mode = 'ok'; codes = []; now = Date.now()
  config = loadConfig({ SERVER_SECRET: 's'.repeat(32), DEV_PRINT_CODES: '1', FREE_QUESTIONS: '2', PLAN_QUESTIONS: '3', ...env })
  store = new Store(':memory:', config.secret, () => now)
  const client = new Anthropic({ apiKey: 'test', baseURL: `http://127.0.0.1:${(fake.address() as AddressInfo).port}`, maxRetries: 0 })
  const app = createApp(config, store, new Claude(config, client), async (_to, digits) => { codes.push(digits) })
  await new Promise<void>(done => { server = serve({ fetch: app.fetch, port: 0, hostname: '127.0.0.1' }, i => { url = `http://127.0.0.1:${i.port}`; done() }) })
}
beforeEach(() => start())

const call = async (path: string, body?: unknown, token?: string, method = body ? 'POST' : 'GET') => {
  const r = await fetch(url + path, { method, headers: { 'content-type': 'application/json', ...(token && { authorization: `Bearer ${token}` }) }, body: body ? JSON.stringify(body) : undefined })
  const text = await r.text()
  return { status: r.status, text, json: text.startsWith('{') ? JSON.parse(text) : null }
}
async function signIn(email = 'ana@example.com') {
  const tv = (await call('/v1/device', {})).json
  const { login } = (await call('/link/email', { code: tv.code, email })).json
  assert.equal((await call('/link/verify', { login, digits: codes.at(-1) })).status, 200)
  return (await call('/v1/device/claim', { secret: tv.secret })).json.token as string
}
const question = { turns: [{ role: 'user', text: 'Hi' }] }

test('a phone signs the TV in, once', async () => {
  const tv = (await call('/v1/device', {})).json
  assert.match(tv.url, new RegExp(`/link\\?code=${tv.code}$`))
  assert.equal((await call('/v1/device/claim', { secret: tv.secret })).json.status, 'waiting')
  const { login } = (await call('/link/email', { code: tv.code, email: 'ana@example.com' })).json
  const wrong = codes[0] === '000000' ? '000001' : '000000'
  assert.equal((await call('/link/verify', { login, digits: wrong })).status, 400)
  assert.equal((await call('/link/verify', { login, digits: codes[0] })).status, 200)
  const claimed = (await call('/v1/device/claim', { secret: tv.secret })).json
  assert.equal(claimed.status, 'ok')
  assert.equal((await call('/v1/device/claim', { secret: tv.secret })).json.status, 'expired')
  assert.deepEqual((await call('/v1/account', undefined, claimed.token)).json, { email: 'ana@example.com', plan: 'free', limit: 2, used: 0, left: 2 })
})

test('a code dies after five wrong tries, and after ten minutes', async () => {
  const tv = (await call('/v1/device', {})).json
  const begin = async () => (await call('/link/email', { code: tv.code, email: 'ana@example.com' })).json.login
  let login = await begin()
  const wrong = codes[0] === '000000' ? '000001' : '000000'
  for (let i = 0; i < 5; i++) await call('/link/verify', { login, digits: wrong })
  assert.match((await call('/link/verify', { login, digits: codes[0] })).json.error, /expired/)
  login = await begin()
  now += 11 * 60_000
  assert.match((await call('/link/verify', { login, digits: codes[1] })).json.error, /expired/)
})

test('sign-in emails are limited per address', async () => {
  const { code } = (await call('/v1/device', {})).json
  const results = []
  for (let i = 0; i < 6; i++) results.push((await call('/link/email', { code, email: 'ana@example.com' })).status)
  assert.deepEqual(results, [200, 200, 200, 200, 200, 429])
  assert.equal(codes.length, 5)
})

test('answers stream, are counted, and stop at the free limit', async () => {
  const token = await signIn()
  const first = await call('/v1/ask', { turns: [{ role: 'user', text: 'One' }, { role: 'assistant', text: 'Two' }, { role: 'user', text: 'Three' }] }, token)
  assert.match(first.text, /event: text\ndata: {"text":"Hello"}/)
  assert.match(first.text, /event: done\ndata: {"note":null,"left":1}/)
  assert.equal(lastRequest.model, 'claude-haiku-5-5')
  assert.equal(lastRequest.fallbacks, undefined)
  assert.deepEqual(lastRequest.messages.map((m: any) => m.role), ['user', 'assistant', 'user'])
  assert.equal(JSON.stringify(lastRequest).includes('ana@'), false)
  assert.equal(store.spentToday(), 200) // 1000 tokens in at $0.10 and 200 out at $0.50, per million
  await call('/v1/ask', question, token)
  const over = await call('/v1/ask', question, token)
  assert.equal(over.status, 402)
  assert.match(over.json.error, /free questions/)
})

test('a question Claude could not answer is not counted', async () => {
  const token = await signIn()
  for (const m of ['down', 'refuse'] as const) {
    mode = m
    assert.match((await call('/v1/ask', question, token)).text, /event: error/)
  }
  assert.equal((await call('/v1/account', undefined, token)).json.left, 2)
})

test('a plan raises the limit, renews monthly and ends', async () => {
  const token = await signIn()
  now = Date.parse('2030-01-20T00:00:00Z')
  assert.equal(store.grantPlan('ana@example.com', 30), true)
  for (let i = 0; i < 3; i++) assert.equal((await call('/v1/ask', question, token)).status, 200)
  assert.equal(store.quota(store.userFor(token)!, { free: 2, paid: 3 }).left, 0)
  now = Date.parse('2030-02-01T00:00:00Z')
  assert.equal((await call('/v1/account', undefined, token)).json.left, 3)
  now = Date.parse('2030-02-20T00:00:00Z')
  assert.equal((await call('/v1/account', undefined, token)).json.plan, 'free')
})

test('deleting an account removes it but does not reset the trial', async () => {
  const token = await signIn('a.na+tv@gmail.com')
  await call('/v1/ask', question, token)
  assert.equal((await call('/v1/account', undefined, token, 'DELETE')).status, 200)
  assert.equal((await call('/v1/account', undefined, token)).status, 401)
  const again = await signIn('ana@gmail.com')
  assert.equal((await call('/v1/account', undefined, again)).json.left, 1)
})

test('the daily cap stops everyone', async () => {
  await start({ DAILY_CAP_USD: '0.0001' })
  const token = await signIn()
  assert.equal((await call('/v1/ask', question, token)).status, 200)
  assert.equal((await call('/v1/ask', question, token)).status, 503)
})

test('one question at a time, and stopping one frees the account and is charged', async () => {
  const token = await signIn()
  mode = 'hang'
  const abort = new AbortController()
  const r = await fetch(url + '/v1/ask', { method: 'POST', headers: { authorization: `Bearer ${token}` }, body: JSON.stringify(question), signal: abort.signal })
  await r.body!.getReader().read()
  assert.equal((await call('/v1/ask', question, token)).status, 409)
  abort.abort()
  mode = 'ok'
  let status = 409
  for (let i = 0; i < 50 && status === 409; i++) { await new Promise(d => setTimeout(d, 20)); status = (await call('/v1/ask', question, token)).status }
  assert.equal(status, 200)
  assert.equal((await call('/v1/account', undefined, token)).json.left, 0)
  assert.equal(store.spentToday(), 100 + config.maxTokens * 0.5 + 200)
})

test('bad input and strangers are turned away', async () => {
  assert.equal((await call('/v1/ask', question)).status, 401)
  assert.equal((await call('/v1/ask', question, 'nope')).status, 401)
  const token = await signIn()
  for (const turns of [[], 'x', [{ role: 'assistant', text: 'a' }], [{ role: 'user', text: ' ' }], [{ role: 'user', text: 'a' }, { role: 'assistant', text: 'b' }], [null]]) {
    assert.equal((await call('/v1/ask', { turns }, token)).status, 400)
  }
  assert.equal((await call('/v1/ask', { turns: [{ role: 'user', text: 'x'.repeat(60_001) }] }, token)).status, 413)
  assert.equal((await call('/v1/account', undefined, token)).json.left, 2)
  assert.equal(canonicalEmail('a@b'), null)
  assert.equal(canonicalEmail('a@b.com\r\nBcc: c@d.com'), null)
})

test('the web app is served with a strict policy, and answers suit the screen', async () => {
  for (const path of ['/', '/app.js', '/style.css', '/manifest.webmanifest', '/icon-192.png', '/icon-512.png']) {
    const r = await fetch(url + path)
    assert.equal(r.status, 200, path)
    assert.match(r.headers.get('content-security-policy')!, /script-src 'self';/)
    await r.arrayBuffer()
  }
  assert.equal((await fetch(url + '/src/main.ts')).status, 404)
  const token = await signIn()
  await call('/v1/ask', question, token)
  assert.match(lastRequest.system, /TV app/)
  await call('/v1/ask', { ...question, screen: 'web' }, token)
  assert.match(lastRequest.system, /phones and computers/)
})

test('unsafe settings are refused', () => {
  const ok = { SERVER_SECRET: 's'.repeat(32) }
  assert.throws(() => loadConfig({ DEV_PRINT_CODES: '1' }), /SERVER_SECRET/)
  assert.throws(() => loadConfig(ok), /RESEND/)
  assert.throws(() => loadConfig({ ...ok, DEV_PRINT_CODES: '1', PUBLIC_URL: 'https://x.com' }), /local testing/)
  assert.throws(() => loadConfig({ ...ok, DEV_PRINT_CODES: '1', DAILY_CAP_USD: 'lots' }), /DAILY_CAP_USD/)
})
