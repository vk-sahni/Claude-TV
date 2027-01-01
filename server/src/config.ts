type Env = Record<string, string | undefined>

function number(env: Env, name: string, fallback: number): number {
  const raw = env[name]
  const value = raw === undefined || raw === '' ? fallback : Number(raw)
  if (!Number.isFinite(value) || value < 0) throw new Error(`${name} must be a number of 0 or more`)
  return value
}

export function loadConfig(env: Env = process.env) {
  const publicUrl = (env.PUBLIC_URL ?? 'http://localhost:8080').replace(/\/+$/, '')
  const secret = env.SERVER_SECRET ?? ''
  if (secret.length < 32) throw new Error('SERVER_SECRET must be at least 32 characters. Make one with: openssl rand -hex 32')
  const resendKey = env.RESEND_API_KEY || null
  const devEmail = env.DEV_PRINT_CODES === '1'
  if (!resendKey && !devEmail) throw new Error('Set RESEND_API_KEY and MAIL_FROM to send sign-in codes (or DEV_PRINT_CODES=1 for local testing)')
  if (resendKey && !env.MAIL_FROM) throw new Error('MAIL_FROM is required with RESEND_API_KEY')
  if (devEmail && publicUrl.startsWith('https:')) throw new Error('DEV_PRINT_CODES is for local testing only')
  return {
    port: number(env, 'PORT', 8080),
    publicUrl,
    secret,
    databasePath: env.DATABASE_PATH ?? 'couchside.db',
    /** Set to 1 only behind a proxy that sets X-Forwarded-For itself. */
    trustProxy: env.TRUST_PROXY === '1',
    resendKey,
    mailFrom: env.MAIL_FROM ?? '',
    model: env.MODEL || 'claude-haiku-5-5',
    /** Dollars per million tokens for MODEL. Used for the spending cap, so update them with the model. */
    inputPrice: number(env, 'INPUT_PRICE', 0.1),
    outputPrice: number(env, 'OUTPUT_PRICE', 0.5),
    maxTokens: number(env, 'MAX_TOKENS', 6000),
    maxChatChars: number(env, 'MAX_CHAT_CHARS', 60_000),
    freeQuestions: number(env, 'FREE_QUESTIONS', 10),
    planQuestions: number(env, 'PLAN_QUESTIONS', 300),
    /** The server stops answering everyone for the rest of the UTC day once this much is spent. */
    dailyCapUsd: number(env, 'DAILY_CAP_USD', 5),
  }
}

export type Config = ReturnType<typeof loadConfig>
