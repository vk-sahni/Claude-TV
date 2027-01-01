import { serve } from '@hono/node-server'
import { createApp } from './app.ts'
import { Claude } from './claude.ts'
import { loadConfig } from './config.ts'
import { mailer } from './mail.ts'
import { Store } from './store.ts'

const config = loadConfig()
if (!process.env.ANTHROPIC_API_KEY) throw new Error('Set ANTHROPIC_API_KEY')
const store = new Store(config.databasePath, config.secret)
const server = serve({ fetch: createApp(config, store, new Claude(config), mailer(config)).fetch, port: config.port }, info =>
  console.log(`Couchside server on port ${info.port}, model ${config.model}, daily cap $${config.dailyCapUsd}`))

for (const signal of ['SIGINT', 'SIGTERM'] as const) {
  process.once(signal, () => {
    server.close(() => { store.close(); process.exit(0) })
    setTimeout(() => process.exit(0), 10_000).unref()
  })
}
