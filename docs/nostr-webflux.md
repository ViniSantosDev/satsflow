# Prova de chave Nostr

A API da issue #6 verifica o controle de uma chave pública. A resposta vale apenas para a requisição atual. Ela não concede acesso às ordens nem emite JWT. Para entrar, use o [fluxo de login e recuperação](identidade-nostr.md) com a ação login. Nunca aceite uma chave retornada pelo cliente como prova anterior.

## Configuração

Por padrão os endpoints ficam desativados. Para ativar o recurso, mantenha a configuração JWT do backend e defina as variáveis abaixo.

```dotenv
APP_NOSTR_ENABLED=true
APP_NOSTR_ORIGIN=https://satsflow.example.org
SPRING_DATA_REDIS_HOST=localhost
SPRING_DATA_REDIS_PORT=6379
```

Use a origem HTTPS exata do navegador em minúsculas, sem caminho, barra final ou porta padrão. Sirva a página e a API na mesma origem. O proxy deve preservar o caminho e o cabeçalho Origin. A URL assinada deriva da configuração do servidor. O limite usa o endereço remoto visto pelo WebFlux. Atrás de um proxy compartilhado, clientes podem dividir a cota. Aplique limites adicionais na borda e não confie em cabeçalhos de IP arbitrários.

Todas as réplicas usam o mesmo Redis 6.2 ou superior, com [GETDEL](https://redis.io/docs/latest/commands/getdel/). O desafio e o identificador do cookie têm 32 bytes aleatórios independentes. A chave no Redis deriva da origem e do identificador. Cada emissão substitui o cookie do navegador. Mantenha um fluxo ativo por navegador e sincronize os relógios do cluster.

## Fluxo do navegador

Ambos os POSTs têm corpo vazio, sem query string. O primeiro fornece um desafio de 60 segundos e um cookie temporário `__Host-satsflow-proof`, Secure, HttpOnly, SameSite=Strict, Path=/. O perfil local de [NIP-98](https://github.com/nostr-protocol/nips/blob/master/98.md) exige exatamente as tags `u`, `method` e `challenge`, em qualquer ordem. A tag adicional mantém o desafio fora da URL. O laboratório Node usa outro formato e continua isolado.

```js
async function verificarChave() {
  const base = '/api/v1/auth/nostr'
  const post = { method: 'POST', redirect: 'error', credentials: 'same-origin' }
  const start = await fetch(base + '/challenge', post)
  if (!start.ok) throw new Error('Desafio indisponível')
  const { url, challenge, created_at } = await start.json()
  if (url !== location.origin + base + '/verify') throw new Error('Destino inválido')
  const event = await window.nostr.signEvent({
    kind: 27235, content: '', created_at,
    tags: [['u', url], ['method', 'POST'], ['challenge', challenge]]
  })
  const response = await fetch(url, {
    ...post, headers: { Authorization: 'Nostr ' + btoa(JSON.stringify(event)) }
  })
  if (!response.ok) throw new Error('Prova recusada')
  return (await response.json()).pubkey
}
```

A API reconstrói o ID conforme [NIP-01](https://github.com/nostr-protocol/nips/blob/master/01.md) e verifica Schnorr BIP-340 com [ACINQ secp256k1-kmp](https://github.com/ACINQ/secp256k1-kmp). A dependência usa JNI. Verifique o suporte da plataforma de implantação. O teste de referência usa uma assinatura produzida pelo @noble/curves 2.5.0, sem a chave privada.

| HTTP | Significado |
|---|---|
| 200 | Desafio emitido ou prova aceita. A verificação retorna apenas pubkey. |
| 400 | Caminho, query ou corpo incompatível. |
| 401 | Prova inválida, expirada, já consumida ou sem cookie correspondente. Obtenha novo desafio. |
| 403 | Origem ausente ou diferente, ou endereço remoto indisponível. |
| 429 | Dez solicitações por endereço e operação na janela de 60 segundos. Aguarde a próxima janela. |
| 503 | Operação indisponível, incluindo falha no Redis. Reinicie o fluxo depois da recuperação. |

O servidor consome o desafio antes de validar a assinatura, inclusive quando a prova é inválida. A atomicidade cobre réplicas da API conectadas ao mesmo primário Redis. Não restaure desafios de backups. Não registre eventos, desafios, cookies ou cabeçalhos de autorização em logs, traces e proxies.
