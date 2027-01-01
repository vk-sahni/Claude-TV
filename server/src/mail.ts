import type { Config } from './config.ts'

export type SendCode = (to: string, digits: string) => Promise<void>

export function mailer(config: Config): SendCode {
  if (!config.resendKey) return async (to, digits) => console.log(`[dev] sign-in code for ${to}: ${digits}`)
  return async (to, digits) => {
    const response = await fetch('https://api.resend.com/emails', {
      method: 'POST',
      headers: { authorization: `Bearer ${config.resendKey}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        from: config.mailFrom,
        to: [to],
        subject: `${digits} is your Couchside code`,
        text: `Your Couchside sign-in code is ${digits}.\n\nIt works for 10 minutes. Enter it only on a page you opened from your own TV. If you didn't ask for it, ignore this email.`,
      }),
      signal: AbortSignal.timeout(10_000),
    })
    if (!response.ok) throw new Error(`Email provider answered ${response.status}`)
  }
}
