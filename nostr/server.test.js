import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { once } from 'node:events'
import { schnorr } from '@noble/curves/secp256k1.js'
import { app } from './server.js'

const secret = schnorr.utils.randomSecretKey()
const pubkey = Buffer.from(schnorr.getPublicKey(secret)).toString('hex')
async function setup(t) {
  let now = 1800000000
  const server = app(() => now).listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => server.close())
  const origin = 'http://localhost:' + server.address().port
  const request = (path, cookie = '', headers = {}) => fetch(origin + path, {
    method: path === '/me' ? 'GET' : 'POST', headers: { origin, cookie, ...headers }
  })
  const cookie = response => response.headers.get('set-cookie').split(';')[0]
  const challenge = await request('/challenge')
  const { path } = await challenge.json()
  const sid = cookie(challenge)
  function sign(overrides = {}, tamper = {}) {
    const event = { pubkey, created_at: now, kind: 27235, content: '',
      tags: [['method', 'POST'], ['u', origin + path]], ...overrides }
    const bytes = JSON.stringify([0, pubkey, event.created_at, event.kind, event.tags, event.content])
    const hash = createHash('sha256').update(bytes).digest()
    event.id = hash.toString('hex')
    event.sig = Buffer.from(schnorr.sign(hash, secret)).toString('hex')
    return 'Nostr ' + Buffer.from(JSON.stringify({ ...event, ...tamper })).toString('base64')
  }
  const login = (authorization, browser = sid) => request(path, browser, { authorization })
  return { request, login, sign, sid, cookie, advance: seconds => { now += seconds } }
}

test('browser binding, concurrent replay, rotation and logout', async t => {
  const { request, login, sign, sid, cookie } = await setup(t)
  const proof = sign()
  assert.equal((await login(proof, '')).status, 401)
  const results = await Promise.all([login(proof), login(proof)])
  assert.deepEqual(results.map(r => r.status).sort(), [200, 401])
  const session = cookie(results.find(r => r.ok))
  assert.notEqual(session, sid)
  assert.equal((await request('/me', sid)).status, 401)
  assert.deepEqual(await (await request('/me', session)).json(), { pubkey, expires_at: 1800000300 })
  await request('/logout', session)
  assert.equal((await request('/me', session)).status, 401)
})

test('origin, challenge TTL and session TTL', async t => {
  const a = await setup(t)
  assert.equal((await a.request('/challenge', '', { origin: 'https://example.org' })).status, 403)
  a.advance(60)
  assert.equal((await a.login(a.sign())).status, 401)
  const b = await setup(t)
  const session = b.cookie(await b.login(b.sign()))
  b.advance(300)
  assert.equal((await b.request('/me', session)).status, 401)
})

for (const [name, fields, tamper] of [
  ['wrong kind', { kind: 1 }], ['stale', { created_at: 1799999940 }],
  ['future', { created_at: 1800000060 }], ['unexpected content', { content: 'x' }],
  ['wrong URL', { tags: [['u', 'https://example.org'], ['method', 'POST']] }],
  ['duplicate tags', { tags: [['method', 'POST'], ['method', 'POST']] }],
  ['signature', {}, { sig: '0'.repeat(128) }], ['event ID', {}, { id: '0'.repeat(64) }]
]) test('reject ' + name, async t => {
  const { login, sign } = await setup(t)
  assert.equal((await login(sign(fields, tamper))).status, 401)
  assert.equal((await login(sign())).status, 401)
})
