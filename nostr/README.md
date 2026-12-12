# Login Nostr local

Experimento independente na branch develop. Node 22.12+ ou 24. Na pasta nostr:

    npm ci --ignore-scripts
    npm test
    npm start

Abra http://localhost:8787 com uma extensão [NIP-07](https://github.com/nostr-protocol/nips/blob/master/07.md) e uma identidade descartável. Confira o evento antes de assinar. Recarregue para verificar a sessão e clique em Sair. Nenhum relay é necessário.

## Limites de confiança

- Perfil restrito de [NIP-98](https://github.com/nostr-protocol/nips/blob/master/98.md) com POST vazio, duas tags, desafio aleatório na URL e assinatura Schnorr do hash [NIP-01](https://github.com/nostr-protocol/nips/blob/master/01.md). Uma tentativa por desafio em 60 segundos, vinculada ao cookie. A sessão opaca expira em cinco minutos.
- Apenas loopback, HTTP, um processo, até 1000 entradas em memória. Cookies de localhost são compartilhados entre portas. Use ambiente isolado. Reiniciar encerra as sessões. Não publique nem exponha via túnel.
- O servidor conhece a chave pública. Usar uma chave social permite correlacionar atividade. A prova não demonstra reputação, identidade civil, pagamento ou posse de BTC.
- Sem integração com JWT, usuários, ordens ou custódia. Não aceite o cookie deste laboratório no backend.

## Antes de integrar

Implementar verificação no WebFlux com origem HTTPS configurada, limitação de tentativas, consumo atômico com TTL no Redis e cookie Secure. Vincular chave única a UUID após reautenticação, verificar suspensão e definir recuperação e revogação. Exigir autorização específica para cada operação financeira. Não registrar cookies, cabeçalhos de autenticação ou desafios.

## Validação com extensão real

A suíte de navegador usa nos2x 2.5.2 publicada na Chrome Web Store e Playwright 1.66.0. A extensão gera uma identidade descartável pelo próprio botão `generate`. Cada assinatura é aprovada na janela `authorize just this`. Nenhuma chave é lida pelo teste ou exportada. O perfil temporário é removido ao encerrar.

Na pasta `nostr`, com Node 24 e Python 3:

```bash
npm ci --ignore-scripts
python3 scripts/prepare-nos2x.py
npx playwright install --with-deps chromium
npm test
npm run test:e2e
```

A preparação verifica o SHA-256 e a versão do pacote antes de extrair. Se o pacote publicado mudar, o teste para até que a atualização seja revisada. Execute em máquina ou runner Linux com suporte a Chromium completo e extensões. O teste cria seu próprio servidor na porta 8787 e precisa que ela esteja livre.

A suíte leva cerca de sete minutos para exercitar os prazos reais de 60 segundos do desafio e cinco minutos da sessão. Inclui entrada, recarga, cookie HttpOnly/SameSite, saída, recusa, desafio vencido e ausência de extensão. Usa perfil e cookies separados para o cenário sem assinador. O workflow [Nostr login](../.github/workflows/nostr.yml) executa a mesma suíte nos PRs do laboratório. Capturas, vídeos e traces estão desativados para evitar exportar os dados da identidade de teste.
