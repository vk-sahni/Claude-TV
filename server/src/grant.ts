// Gives someone a paid plan by hand: npm run grant -- person@example.com 30
import { loadConfig } from './config.ts'
import { canonicalEmail, Store } from './store.ts'

const email = canonicalEmail(process.argv[2] ?? '')
const days = Number(process.argv[3])
if (!email || !Number.isInteger(days) || days < 1) {
  console.error('Usage: npm run grant -- person@example.com 30')
  process.exit(1)
}
const config = loadConfig()
const store = new Store(config.databasePath, config.secret)
const found = store.grantPlan(email, days)
store.close()
console.log(found ? `${email} has ${days} more days` : `Nobody has signed in as ${email}`)
process.exit(found ? 0 : 1)
