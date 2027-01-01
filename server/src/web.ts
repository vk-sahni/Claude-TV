import { readFileSync } from 'node:fs'
import type { Hono } from 'hono'

const FILES = {
  '/': ['index.html', 'text/html; charset=utf-8'],
  '/app.js': ['app.js', 'text/javascript; charset=utf-8'],
  '/style.css': ['style.css', 'text/css; charset=utf-8'],
  '/manifest.webmanifest': ['manifest.webmanifest', 'application/manifest+json'],
  '/icon-192.png': ['icon-192.png', 'image/png'],
  '/icon-512.png': ['icon-512.png', 'image/png'],
}

/** Serves the web app: the same Couchside account in any browser. */
export function addWebApp(app: Hono) {
  for (const [path, [file, type]] of Object.entries(FILES)) {
    const content = new Uint8Array(readFileSync(new URL(`../web/${file}`, import.meta.url)))
    app.get(path, c => c.body(content, 200, {
      'content-type': type,
      'cache-control': 'no-cache',
      'x-content-type-options': 'nosniff',
      'referrer-policy': 'no-referrer',
      'content-security-policy': "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; manifest-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
    }))
  }
}
