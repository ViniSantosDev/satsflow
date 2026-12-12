import { test, expect, chromium } from '@playwright/test'
import { mkdtemp, rm, readFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'

const origin = 'http://localhost:8787'
let context, profile, extensionId

test.beforeAll(async () => {
  const extension = resolve('.cache/nos2x')
  const manifest = JSON.parse(await readFile(join(extension, 'manifest.json'), 'utf8'))
  expect(manifest.version).toBe('2.5.2')
  profile = await mkdtemp(join(tmpdir(), 'satsflow-nip07-'))
  context = await chromium.launchPersistentContext(profile, {
    channel: 'chromium',
    headless: true,
    args: [
      '--disable-extensions-except=' + extension,
      '--load-extension=' + extension
    ]
  })
  const worker = context.serviceWorkers()[0] ?? await context.waitForEvent('serviceworker')
  extensionId = new URL(worker.url()).host
  const options = await context.newPage()
  await options.goto('chrome-extension://' + extensionId + '/options.html')
  // Generate inside the real extension. Never read or export the disposable key.
  await options.getByRole('button', { name: 'generate', exact: true }).click()
  await options.getByRole('button', { name: 'save', exact: true }).click()
  await expect(options.getByRole('button', { name: 'save', exact: true })).toBeDisabled()
  const cdp = await context.newCDPSession(options)
  console.log('Browser ' + (await cdp.send('Browser.getVersion')).product + ', nos2x ' + manifest.version)
  await options.close()
})

test.afterAll(async () => {
  await context?.close()
  if (profile) await rm(profile, { recursive: true, force: true })
})

async function openLab() {
  const page = await context.newPage()
  await page.goto(origin)
  await expect.poll(() => page.evaluate(() => !!window.nostr?.signEvent)).toBe(true)
  await expect(page.getByRole('status')).toHaveText('Sem sessão ativa.')
  return page
}

async function requestSignature(page) {
  const popup = context.waitForEvent('page')
  await page.getByRole('button', { name: 'Assinar e entrar' }).click()
  const prompt = await popup
  await prompt.waitForLoadState('domcontentloaded')
  expect(new URL(prompt.url()).pathname).toBe('/prompt.html')
  await expect(prompt.getByRole('button', { name: 'authorize just this', exact: true })).toBeVisible()
  // Check request fields without recording the challenge or resulting signature.
  const request = await prompt.locator('pre code').first().textContent()
  const event = JSON.parse(request)
  expect(event.kind).toBe(27235)
  expect(event.content).toBe('')
  expect(event.tags.some(t => t[0] === 'method' && t[1] === 'POST')).toBe(true)
  expect(event.tags.some(t => t[0] === 'u' && t[1].startsWith(origin + '/login?challenge='))).toBe(true)
  return prompt
}

async function signIn(page) {
  const prompt = await requestSignature(page)
  await prompt.getByRole('button', { name: 'authorize just this', exact: true }).click()
  await expect.poll(async () => (await page.getByRole('status').innerText()).startsWith('Chave verificada:')).toBe(true)
  await expect(page.getByRole('button', { name: 'Sair' })).toBeVisible()
}

test('entrada, recarga, cookie protegido e saída com nos2x', async () => {
  const page = await openLab()
  try {
    await signIn(page)
    const cookies = await context.cookies(origin)
    const session = cookies.find(c => c.name === 'sf_demo')
    expect(!!session).toBe(true)
    expect(session.httpOnly).toBe(true)
    expect(session.sameSite).toBe('Strict')
    expect(await page.evaluate(() => document.cookie.includes('sf_demo'))).toBe(false)
    await page.reload()
    await expect.poll(async () => (await page.getByRole('status').innerText()).startsWith('Chave verificada:')).toBe(true)
    await page.getByRole('button', { name: 'Sair' }).click()
    await expect(page.getByRole('status')).toHaveText('Sem sessão ativa.')
    await page.reload()
    await expect(page.getByRole('status')).toHaveText('Sem sessão ativa.')
  } finally {
    await page.close()
  }
})

test('recusa na extensão mantém a sessão fechada', async () => {
  const page = await openLab()
  try {
    const prompt = await requestSignature(page)
    await prompt.getByRole('button', { name: 'reject', exact: true }).click()
    await expect(page.getByRole('status')).toContainText('Assinatura cancelada')
    expect((await page.request.get(origin + '/me')).status()).toBe(401)
    await expect(page.getByRole('button', { name: 'Assinar e entrar' })).toBeEnabled()
  } finally {
    await page.close()
  }
})

test('desafio vencido é recusado após autorização real', async () => {
  const page = await openLab()
  try {
    const prompt = await requestSignature(page)
    await new Promise(r => setTimeout(r, 61_000))
    await prompt.getByRole('button', { name: 'authorize just this', exact: true }).click()
    await expect(page.getByRole('status')).toContainText('inválida ou expirada')
    expect((await page.request.get(origin + '/me')).status()).toBe(401)
  } finally {
    await page.close()
  }
})

test('sessão expira após cinco minutos mesmo depois de recarregar', async () => {
  test.setTimeout(330_000)
  const page = await openLab()
  try {
    await signIn(page)
    await page.reload()
    await expect.poll(async () => (await page.getByRole('status').innerText()).startsWith('Chave verificada:')).toBe(true)
    await expect.poll(async () => (await page.getByRole('status').innerText()) === 'Sem sessão ativa.', { timeout: 315_000 }).toBe(true)
    expect((await page.request.get(origin + '/me')).status()).toBe(401)
  } finally {
    await page.close()
  }
})

test('ausência de extensão apresenta orientação sem autenticar', async () => {
  const plain = await chromium.launch({ channel: 'chromium' })
  try {
    const page = await plain.newPage()
    await page.goto(origin)
    await expect(page.getByRole('status')).toHaveText('Sem sessão ativa.')
    await page.getByRole('button', { name: 'Assinar e entrar' }).click()
    await expect(page.getByRole('status')).toHaveText('Extensão NIP-07 não encontrada.')
    expect((await page.request.get(origin + '/me')).status()).toBe(401)
  } finally {
    await plain.close()
  }
})
