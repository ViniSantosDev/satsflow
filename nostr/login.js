const statusLine = document.querySelector('[role=status]')
const login = document.querySelector('#login')
const logout = document.querySelector('#logout')

async function post(path, headers = {}) {
  const response = await fetch(path, { method: 'POST', headers, redirect: 'error' })
  if (!response.ok) throw new Error()
  return response.json()
}

async function refresh() {
  const response = await fetch('/me')
  const { pubkey } = await response.json()
  statusLine.textContent = pubkey ? 'Chave verificada: ' + pubkey : 'Sem sessão ativa.'
  login.hidden = !!pubkey
  logout.hidden = !pubkey
}

login.onclick = async () => {
  if (!window.nostr?.signEvent) {
    statusLine.textContent = 'Extensão NIP-07 não encontrada.'
    return
  }
  login.disabled = true
  try {
    const { path, created_at } = await post('/challenge')
    const signed = await window.nostr.signEvent({
      kind: 27235, created_at, content: '',
      tags: [['u', location.origin + path], ['method', 'POST']]
    })
    const { pubkey, id, sig, kind, tags, content } = signed
    const event = { pubkey, id, sig, kind, tags, content, created_at }
    await post(path, { Authorization: 'Nostr ' + btoa(JSON.stringify(event)) })
    await refresh()
    setTimeout(refresh, 301000)
  } catch {
    statusLine.textContent = 'Assinatura cancelada, inválida ou expirada. Tente novamente.'
  } finally {
    login.disabled = false
  }
}
logout.onclick = () => post('/logout').then(refresh).catch(() => {
  statusLine.textContent = 'Não foi possível confirmar a saída.'
})
refresh()
