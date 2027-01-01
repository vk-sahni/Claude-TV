import { createHash, createHmac, randomBytes, randomInt, randomUUID } from 'node:crypto'
import { DatabaseSync } from 'node:sqlite'

const MINUTE = 60_000
const DEVICE_LIFE = 15 * MINUTE
const LOGIN_LIFE = 10 * MINUTE
const MAX_CODE_TRIES = 5
// No 0/O, 1/I/L, or vowels, so codes are easy to read across a room and never spell anything.
const CODE_LETTERS = '23456789BCDFGHJKMNPQRSTVWXZ'

export type User = { id: string; email: string; plan_until: number }
export type Quota = { plan: 'free' | 'paid'; limit: number; used: number; left: number }
export type Reservation = { undo: () => void }

const sha = (value: string) => createHash('sha256').update(value).digest('hex')
const token = () => randomBytes(32).toString('base64url')

/** Gmail ignores dots and +tags, so each would otherwise be a fresh free trial. */
export function canonicalEmail(raw: string): string | null {
  const email = raw.trim().toLowerCase()
  if (email.length > 254 || !/^[^\s@<>",;:\\()[\]]+@[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(email)) return null
  let [local, domain] = email.split('@')
  if (domain === 'googlemail.com') domain = 'gmail.com'
  if (domain === 'gmail.com') local = local.split('+')[0].replaceAll('.', '')
  return local ? `${local}@${domain}` : null
}

export class Store {
  private db: DatabaseSync
  private secret: string
  private now: () => number

  constructor(path: string, secret: string, now: () => number = Date.now) {
    this.db = new DatabaseSync(path)
    this.secret = secret
    this.now = now
    this.db.exec(`
      PRAGMA journal_mode = WAL;
      PRAGMA foreign_keys = ON;
      PRAGMA busy_timeout = 5000;
      CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, email TEXT NOT NULL UNIQUE, plan_until INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL) STRICT;
      CREATE TABLE IF NOT EXISTS sessions (token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, created INTEGER NOT NULL) STRICT;
      CREATE TABLE IF NOT EXISTS devices (secret_hash TEXT PRIMARY KEY, code TEXT NOT NULL UNIQUE, user_id TEXT REFERENCES users(id) ON DELETE CASCADE, expires INTEGER NOT NULL) STRICT;
      CREATE TABLE IF NOT EXISTS logins (id TEXT PRIMARY KEY, email TEXT NOT NULL, device_code TEXT NOT NULL, digits_hash TEXT NOT NULL, tries INTEGER NOT NULL DEFAULT 0, expires INTEGER NOT NULL) STRICT;
      CREATE TABLE IF NOT EXISTS usage (user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, month TEXT NOT NULL, count INTEGER NOT NULL, PRIMARY KEY (user_id, month)) STRICT;
      -- Keyed by a one-way hash and kept after an account is deleted, so deleting doesn't reset the trial.
      CREATE TABLE IF NOT EXISTS trials (email_hash TEXT PRIMARY KEY, count INTEGER NOT NULL) STRICT;
      CREATE TABLE IF NOT EXISTS spend (day TEXT PRIMARY KEY, micros INTEGER NOT NULL) STRICT;
    `)
  }

  close() { this.db.close() }

  private hmac(value: string) { return createHmac('sha256', this.secret).update(value).digest('hex') }

  // ---- Signing in ----

  /** A TV asks to be linked. It keeps the secret and shows the code. */
  startDevice(): { secret: string; code: string } {
    this.db.prepare('DELETE FROM devices WHERE expires < ?').run(this.now())
    const secret = token()
    const code = Array.from({ length: 8 }, () => CODE_LETTERS[randomInt(CODE_LETTERS.length)]).join('')
    this.db.prepare('INSERT INTO devices (secret_hash, code, expires) VALUES (?, ?, ?)').run(sha(secret), code, this.now() + DEVICE_LIFE)
    return { secret, code }
  }

  deviceWaiting(code: string): boolean {
    return !!this.db.prepare('SELECT 1 FROM devices WHERE code = ? AND user_id IS NULL AND expires > ?').get(code, this.now())
  }

  /** Creates the six-digit code that is emailed. */
  startLogin(email: string, deviceCode: string): { id: string; digits: string } {
    this.db.prepare('DELETE FROM logins WHERE expires < ?').run(this.now())
    const id = token()
    const digits = String(randomInt(1_000_000)).padStart(6, '0')
    this.db.prepare('INSERT INTO logins (id, email, device_code, digits_hash, expires) VALUES (?, ?, ?, ?, ?)')
      .run(id, email, deviceCode, this.hmac(`${id}:${digits}`), this.now() + LOGIN_LIFE)
    return { id, digits }
  }

  finishLogin(id: string, digits: string): 'ok' | 'wrong' | 'expired' {
    const login = this.db.prepare('UPDATE logins SET tries = tries + 1 WHERE id = ? AND expires > ? AND tries < ? RETURNING email, device_code, digits_hash')
      .get(id, this.now(), MAX_CODE_TRIES) as { email: string; device_code: string; digits_hash: string } | undefined
    if (!login) return 'expired'
    if (this.hmac(`${id}:${digits}`) !== login.digits_hash) return 'wrong'
    this.db.prepare('DELETE FROM logins WHERE id = ?').run(id)
    const user = this.db.prepare('INSERT INTO users (id, email, created) VALUES (?, ?, ?) ON CONFLICT (email) DO UPDATE SET email = excluded.email RETURNING id')
      .get(randomUUID(), login.email, this.now()) as { id: string }
    const linked = this.db.prepare('UPDATE devices SET user_id = ? WHERE code = ? AND user_id IS NULL AND expires > ?').run(user.id, login.device_code, this.now())
    return linked.changes ? 'ok' : 'expired'
  }

  /** The TV polls with its secret. An approved device is exchanged for a session exactly once. */
  claimDevice(secret: string): { status: 'waiting' | 'expired' } | { status: 'ok'; token: string } {
    const hash = sha(secret)
    const device = this.db.prepare('SELECT user_id FROM devices WHERE secret_hash = ? AND expires > ?').get(hash, this.now()) as { user_id: string | null } | undefined
    if (!device) return { status: 'expired' }
    if (!device.user_id) return { status: 'waiting' }
    const session = token()
    this.db.prepare('DELETE FROM devices WHERE secret_hash = ?').run(hash)
    this.db.prepare('INSERT INTO sessions (token_hash, user_id, created) VALUES (?, ?, ?)').run(sha(session), device.user_id, this.now())
    return { status: 'ok', token: session }
  }

  userFor(session: string): User | null {
    return (this.db.prepare('SELECT u.id, u.email, u.plan_until FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?')
      .get(sha(session)) as User | undefined) ?? null
  }

  signOut(session: string) { this.db.prepare('DELETE FROM sessions WHERE token_hash = ?').run(sha(session)) }

  deleteUser(user: User) {
    this.db.prepare('DELETE FROM logins WHERE email = ?').run(user.email)
    this.db.prepare('DELETE FROM users WHERE id = ?').run(user.id)
  }

  /** Until payments exist, a plan is granted by hand. Returns false if nobody has that email. */
  grantPlan(email: string, days: number): boolean {
    return this.db.prepare('UPDATE users SET plan_until = MAX(plan_until, ?) + ? WHERE email = ?')
      .run(this.now(), days * 24 * 60 * MINUTE, email).changes > 0
  }

  // ---- Limits ----

  private counter(user: User, limits: { free: number; paid: number }) {
    const paid = user.plan_until > this.now()
    return paid
      ? { plan: 'paid' as const, limit: limits.paid, table: 'usage', where: 'user_id = ? AND month = ?', key: [user.id, this.month()] }
      : { plan: 'free' as const, limit: limits.free, table: 'trials', where: 'email_hash = ?', key: [this.hmac(`trial:${user.email}`)] }
  }

  quota(user: User, limits: { free: number; paid: number }): Quota {
    const c = this.counter(user, limits)
    const used = (this.db.prepare(`SELECT count FROM ${c.table} WHERE ${c.where}`).get(...c.key) as { count: number } | undefined)?.count ?? 0
    return { plan: c.plan, limit: c.limit, used, left: Math.max(0, c.limit - used) }
  }

  /** Counts a question before it is asked, so that parallel requests can't slip past the limit. */
  reserve(user: User, limits: { free: number; paid: number }): Reservation | null {
    const c = this.counter(user, limits)
    const marks = c.key.map(() => '?').join(', ')
    this.db.prepare(`INSERT OR IGNORE INTO ${c.table} VALUES (${marks}, 0)`).run(...c.key)
    const taken = this.db.prepare(`UPDATE ${c.table} SET count = count + 1 WHERE ${c.where} AND count < ?`).run(...c.key, c.limit)
    if (!taken.changes) return null
    return { undo: () => { this.db.prepare(`UPDATE ${c.table} SET count = MAX(0, count - 1) WHERE ${c.where}`).run(...c.key) } }
  }

  /** Whole millionths of a dollar. */
  addSpend(micros: number) {
    this.db.prepare('INSERT INTO spend VALUES (?, ?) ON CONFLICT (day) DO UPDATE SET micros = micros + excluded.micros').run(this.day(), Math.ceil(micros))
  }

  spentToday(): number {
    return (this.db.prepare('SELECT micros FROM spend WHERE day = ?').get(this.day()) as { micros: number } | undefined)?.micros ?? 0
  }

  private day() { return new Date(this.now()).toISOString().slice(0, 10) }
  private month() { return this.day().slice(0, 7) }
}
