# Identidade Nostr e sessões

A identidade é pseudônima. O operador conhece a chave pública e o UUID. Uma contraparte que conheça o apelido pode correlacionar suas interações. A API pública retorna somente um apelido aleatório. O JWT é privado e contém o UUID no campo `sub`. Nunca publique o JWT em relays.

## Preparação

Use PostgreSQL 15 ou 16 com Redis 6.2+, HTTPS e as variáveis de [Nostr no WebFlux](nostr-webflux.md) e de [JWT](../README.md). Em banco novo, aplique primeiro `src/main/resources/schema-postgres.sql`. Em banco já existente com a tabela `users` do projeto, aplique a migração adicional com um usuário autorizado a alterar a tabela.

```bash
psql -v ON_ERROR_STOP=1 --single-transaction -f src/main/resources/nostr-identity.sql
```

O perfil prod e o Compose carregam os dois scripts na inicialização. O perfil dev exige a aplicação manual. Confira os dados de conexão antes de iniciar. A migração preserva os IDs e hashes existentes, permite e-mail e senha nulos, gera apelidos independentes e cria as tabelas de chaves e sessões. A suspensão usa `users.is_active=false` e um gatilho revoga as sessões na mesma transação.

Com `APP_NOSTR_ENABLED=true`, as rotas protegidas aceitam somente JWTs de sessão Nostr com registro ativo. Com o recurso desativado, o validador anterior continua disponível para tokens externos e rejeita tokens de sessão Nostr. Mantenha a opção e os segredos iguais em todas as réplicas.

## Login pelo navegador

O primeiro login cria uma conta. Para manter uma conta antiga, faça o vínculo **antes** do primeiro login. O servidor nunca une contas automaticamente. Uma chave que já pertence a uma conta ou foi aposentada não pode ser vinculada novamente.

```js
async function entrar() {
  const base = '/api/v1/auth/nostr'
  const post = { method: 'POST', credentials: 'same-origin', redirect: 'error' }
  const start = await fetch(base + '/challenge', {
    ...post, headers: { 'X-Nostr-Action': 'login' }
  })
  if (!start.ok) throw new Error('Desafio indisponível')
  const { url, challenge, created_at } = await start.json()
  if (url !== location.origin + base + '/login') throw new Error('Destino inválido')
  const event = await window.nostr.signEvent({
    kind: 27235, content: '', created_at,
    tags: [['u', url], ['method', 'POST'], ['challenge', challenge]]
  })
  const result = await fetch(url, {
    ...post, headers: { Authorization: 'Nostr ' + btoa(JSON.stringify(event)) }
  })
  if (!result.ok) throw new Error('Login recusado')
  return (await result.json()).access_token
}
```

Guarde o token em memória. A resposta contém `access_token`, `token_type=Bearer` e `expires_in=900`. Envie `Authorization: Bearer <token>` em cada requisição protegida. O servidor valida assinatura, emissor, audiência, prazo, usuário ativo e o par `sub` e `jti` no banco. Após 15 minutos, faça nova assinatura. A revogação alcança novas requisições. Não interrompe requisições já em andamento.

| Rota | Resultado |
|---|---|
| GET /api/v1/session/me | Apelido da conta autenticada |
| GET /api/v1/profiles/{alias} | Somente o apelido. Conta inexistente ou suspensa retorna 404 |
| POST /api/v1/session/logout | Revoga apenas o token apresentado e retorna 204 |

## Vínculo e troca de chaves

Cada ação começa com um novo POST vazio em `/api/v1/auth/nostr/challenge`. Defina `X-Nostr-Action` como o nome da operação. Confira a URL retornada e assine as três tags do exemplo, acrescentando a tag indicada abaixo quando necessário. Envie a prova no cabeçalho Authorization do POST vazio para a URL retornada. SHA-256 usa UTF-8 e resultado hexadecimal minúsculo. Uma tentativa consome o desafio.

| Ação | Quem assina e o que enviar | Resultado |
|---|---|---|
| verify (padrão) | Prova simples | Chave verificada, sem sessão |
| link | Nova chave com tag `["account", SHA256(username)]`. Enviar nome em `X-Account-Name` e senha atual em `X-Account-Password` por HTTPS. Requer conta ativa com BCrypt e sem chave ativa. | 204, preserva UUID. Faça login com a chave vinculada |
| rotate | Chave atual assina também `["replacement", novaPubkeyHex]`. A nova chave assina as três tags básicas com a mesma URL e desafio. Enviar a segunda prova em `X-New-Proof` com o prefixo Nostr. | 204, substitui a chave e revoga todas as sessões e o código de recuperação |
| recovery-code | Chave atual assina uma prova nova. | 200 com `recovery_code` somente na primeira emissão para a chave ativa. Guardar offline. |
| recover | Nova chave assina também `["recovery", SHA256(codigo)]`. Enviar o código original em `X-Recovery-Code`. | 204, substitui a chave, consome o código e revoga todas as sessões |

Cadastre a recuperação antes da perda da chave. Somente o hash do código aleatório de 32 bytes fica no banco. Depois de trocar a chave, faça novo login e gere outro código. Sem chave e sem código não existe recuperação pelo suporte. Quem obtiver o código pode assumir a conta com uma nova chave. Uma chave comprometida ainda permite rotação. Não há segundo fator obrigatório para a rotação normal. Contas suspensas não podem usar esses fluxos.

Configure proxies, APM e logs para não registrar cabeçalhos de prova, senha, recuperação, cookies ou respostas de login. Não use dados reais no MVP. Sessões vencidas são removidas no próximo login da conta. As chaves aposentadas permanecem reservadas para impedir novo cadastro.

## Testes de integração

Use serviços descartáveis no loopback. O teste conecta ao banco `postgres` como `testuser` com senha `test-only` e altera seu esquema. Não aponte para dados compartilhados.

```bash
SATSFLOW_TEST_REDIS_PORT=6379 SATSFLOW_TEST_POSTGRES_PORT=5432 ./gradlew clean test
```

O CI fornece PostgreSQL 16 e Redis 7. A suíte usa duas réplicas WebFlux, assinaturas de teste, vínculo BCrypt, expiração, revogação, suspensão, conflito na troca de chave e consumo único do código de recuperação.
