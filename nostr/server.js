import { createServer } from 'node:http'
import { randomBytes, createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'
import { schnorr } from '@noble/curves/secp256k1.js'

const token = () => randomBytes(32).toString('hex')
const assets = new Map(['index.html', 'login.js'].map(file =>
  ['/' + (file === 'index.html' ? '' : file), readFileSync(new URL(file, import.meta.url))]))

function verify(header, url, now) {
  try {
    if (!/^Nostr [a-zA-Z0-9+/]{1,2048}={0,2}$/.test(header)) return
    const { pubkey, id, sig, kind, content, tags, created_at } =
      JSON.parse(Buffer.from(header.slice(6), 'base64').toString('utf8'))
    if (![pubkey, id, sig].every(v => typeof v === 'string' && /^[0-9a-f]+$/.test(v)) ||
        pubkey.length !== 64 || id.length !== 64 || sig.length !== 128) return
    if (kind !== 27235 || content !== '' || !Number.isSafeInteger(created_at) ||
        Math.abs(now - created_at) >= 60) return
    const expected = [['u', url], ['method', 'POST']]
    if (!Array.isArray(tags) || tags.length !== 2 ||
        !expected.every(pair => tags.some(t => JSON.stringify(t) === JSON.stringify(pair)))) return
    const serialized = JSON.stringify([0, pubkey, created_at, kind, tags, content])
    const hash = createHash('sha256').update(serialized).digest()
    if (hash.toString('hex') === id && schnorr.verify(Buffer.from(sig, 'hex'), hash, Buffer.from(pubkey, 'hex')))
      return pubkey
  } catch {
    return undefined
  }
}

export function app(clock = () => Math.floor(Date.now() / 1000)) {
  const entries = new Map()
  return createServer({ maxHeaderSize: 8192 }, (req, res) => {
    const host = 'localhost:' + req.socket.localPort
    const origin = 'http://' + host
    const now = clock()
    res.setHeader('Cache-Control', 'no-store')
    res.setHeader('Referrer-Policy', 'no-referrer')
    res.setHeader('X-Content-Type-Options', 'nosniff')
    res.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'")
    const send = (code, data = {}) => {
      res.writeHead(code, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify(data))
    }
    if (req.headers.host !== host || (req.method === 'POST' && req.headers.origin !== origin))
      return send(403)
    if (req.headers['transfer-encoding'] || Number(req.headers['content-length'] ?? 0) !== 0)
      return send(400)
    if (req.method === 'GET' && assets.has(req.url)) {
      res.writeHead(200, { 'Content-Type': req.url === '/' ? 'text/html; charset=utf-8' : 'text/javascript' })
      return res.end(assets.get(req.url))
    }
    for (const [key, value] of entries) if (value.until <= now) entries.delete(key)
    const sid = /(?:^|; *)sf_demo=([a-f0-9]{64})(?:;|$)/.exec(req.headers.cookie)?.[1]
    const current = entries.get(sid)
    const rotate = (value, ttl) => {
      entries.delete(sid)
      const key = token()
      if (ttl) entries.set(key, { ...value, until: now + ttl })
      res.setHeader('Set-Cookie', 'sf_demo=' + key + '; HttpOnly; SameSite=Strict; Path=/; Max-Age=' + ttl)
    }
    if (req.method === 'GET' && req.url === '/me')
      return current?.pubkey ? send(200, { pubkey: current.pubkey, expires_at: current.until }) : send(401)
    if (req.method !== 'POST') return send(404)
    if (req.url === '/logout') {
      rotate({}, 0)
      return send(200)
    }
    if (req.url === '/challenge') {
      if (entries.size >= 1000) return send(429)
      const path = '/login?challenge=' + token()
      rotate({ path }, 60)
      return send(200, { path, created_at: now })
    }
    if (!current?.path || req.url !== current.path) return send(401)
    // Consume before verification, synchronously in this single process.
    entries.delete(sid)
    const pubkey = verify(req.headers.authorization, origin + current.path, now)
    if (!pubkey) return send(401)
    rotate({ pubkey }, 300)
    send(200, { pubkey })
  })
}
if (import.meta.url === pathToFileURL(process.argv[1]).href)
  app().listen(8787, '127.0.0.1', () => console.log('http://localhost:8787'))
