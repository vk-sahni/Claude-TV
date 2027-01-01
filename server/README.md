# Couchside server

Lets people use Couchside without an API key. They sign in with an email code, get a few free questions, and the
server asks Claude with your key. It stores emails, sign-ins and question counts. It never stores questions or answers.

## Phones, computers and other TVs

The server's own address is the web app (`web/`): the same account and question limits as the TV app, in any modern browser.
There is nothing to build. To add it like an app:

- **iPhone, iPad:** open the address in Safari, then Share → Add to Home Screen
- **Android phone, Windows, Mac, Linux:** open it in Chrome or Edge, then menu → Install (or Add to Home screen)
- **Other TVs (Samsung, LG):** open it in the TV's browser. Not yet tried on a real one.

Chats are kept on each device and don't sync between devices.

## Try it on your computer

Needs Node 22.18 or later.

```
npm install
ANTHROPIC_API_KEY=... SERVER_SECRET=$(openssl rand -hex 32) DEV_PRINT_CODES=1 npm start
npm test
```

Then open http://localhost:8080. `DEV_PRINT_CODES=1` prints sign-in codes instead of emailing them, and is refused on an https address.

## Put it online

1. Pick a host that runs a Dockerfile, gives you https, and has a **persistent disk**. Mount the disk at `/data`,
   writable by user 1000.
   Without one, every restart forgets all accounts.
2. Set the values in `.env.example` as the host's secrets. Emails need a domain verified at resend.com.
3. Run exactly **one** copy. The database and rate limits live in that one process.
4. Check that `https://your-address/health` says `ok`.
5. Build the app for it: `./gradlew assembleRelease -PcouchsideServerUrl=https://your-address`

Back up `/data/couchside.db`: it's the only record of who has a plan.

## Protecting your money

- `DAILY_CAP_USD` stops all answers for the rest of the UTC day once that much is spent. Questions already running
  can go slightly over it. Also set a monthly spending limit in Claude Console, which is the real backstop.
- `FREE_QUESTIONS` is per email address, for life. Someone with many addresses can get many trials.
- `PLAN_QUESTIONS` is per calendar month (UTC).

## Payments

Not built yet. To give someone a plan by hand, run this on the server: `npm run grant -- person@example.com 30`
