# Satsflow · Modelo de ameaças e custódia do MVP

Decisão proposta para a [issue #4](https://github.com/ViniSantosDev/satsflow/issues/4) sobre a base `develop` em `07e6209`. Revisar a cada mudança de provedor, chave, fluxo de pagamento ou política de arbitragem.

**Limite atual: simulação local com dados sintéticos.** O MVP não aceita Pix real, BTC real, chaves de carteiras pessoais nem relays públicos. A primeira experiência Lightning será em regtest isolado. Estas regras são critérios para implementar e testar. A publicação deste documento não ativa controles no servidor.

## 1. O que o código já faz

Os caminhos abaixo partem de [src/main/kotlin/br/com/vinisantosdev/satsflow](../src/main/kotlin/br/com/vinisantosdev/satsflow).

| Evidência | Consequência | Correção a validar |
|---|---|---|
| `config/SecurityConfig.kt` permite leitura pública de ordens e SSE. `dto/OrderResponse.kt` contém `userId`. | Observadores podem agrupar ofertas pelo UUID. | #9 · Inspecionar JSON, cache e SSE. Expor só referência da oferta e termos públicos, sem identificador estável da conta. |
| `usecase/OrderUseCase.kt` tenta o encontro durante a criação, usa o menor volume e marca ambas as ordens como casadas. | Pode haver divergência sobre o saldo restante e o valor autorizado. | #8 · No primeiro MVP, aceitar apenas volumes iguais e termos congelados. Testar concorrência, cancelamento e expiração na mesma transação. |
| `usecase/ChatUseCase.kt` verifica os participantes e persiste o campo `content` recebido. | Não há garantia de criptografia ponta a ponta nesse caminho. | #11 · Retirar o conteúdo do backend e verificar o transporte cifrado entre dois clientes de teste. |
| `domain/EscrowTransaction.kt` e `enuns/EscrowStatus.kt` representam estados locais. `infra/MockPriceQuoteService.kt` fornece preço fixo. | Nenhum desses campos comprova reserva, preço de mercado ou liquidação. | #7 e #9 · Identificar simulação na tela. Exigir consulta independente ao nó antes de avançar. |

## 2. Quem vê o quê e quem pode agir

O comprador adquire sats e envia BRL simulados. O vendedor fornece sats e recebe BRL simulados. O operador controla API, banco, infraestrutura e distribuição do frontend. Um operador comprometido pode alterar o cliente entregue, mesmo com mensagens cifradas.

| Etapa | Dados visíveis | Autoridade e condição para avançar |
|---|---|---|
| Entrada (#6, #10) | O assinador local vê o pedido. A API vê a chave pública, origem, IP durante a conexão e vínculo ao UUID. | O usuário assina o desafio. A API emite sessão limitada. Nenhum movimento de fundos. Nunca enviar a chave privada. |
| Oferta e aceite (#8, #9) | Público vê referência, lado, preço, limites, método e prazo. API conhece as partes. | Autor cancela oferta aberta. Outra conta aceita. Servidor reserva uma única vez na base. Nenhuma transferência. |
| Conversa (#11) | As partes leem as mensagens. Relay privado vê envelopes, chave pública externa do destinatário, horário de chegada, tamanho e IP da conexão. | Só os clientes cifram e decifram. Uma mensagem não autoriza pagamento, saque ou troca de destino. |
| Garantia (#7) | Nó e serviço Lightning conhecem valor, hash, prazos e estado. API recebe referência opaca e estado mínimo. | Vendedor inicia a reserva de teste. O adaptador consulta o nó e confere rede, hash único, valor integral e prazo útil antes de permitir a etapa em BRL. |
| Pagamento simulado | Só as partes e o simulador local veem a referência sintética. A API recebe declaração de pagamento e confirmação separadas. | Comprador declara pagamento. Vendedor confere crédito no simulador e confirma com nova autorização vinculada à negociação. Recibo ou declaração isolados não liberam sats. |
| Conclusão | Participantes veem resultado e valores. Adaptador conhece destino e resultado de cada operação. | Serviço executor autorizado liquida a reserva e paga o destino previamente aprovado pelo comprador em operações distintas. Só concluir após verificar ambas no nó. |
| Cancelamento e disputa (#13) | Árbitro designado vê termos, estados e apenas evidências voluntárias do caso. Operador pode acessar o que for armazenado em claro. | Antes de pagar, cancelar reserva não liquidada se o estado permitir. Em disputa, bloquear automação. Árbitro registra decisão, revisor independente aprova, executor verifica estado e aplica uma vez. Nenhum árbitro recebe credenciais do nó. |

### Decisão sobre custódia

Para #7, testar **hold invoice em regtest com operador de confiança explícita**. O serviço de garantia de teste controla o nó recebedor e o segredo de liquidação. A API web não recebe esse segredo nem credenciais de gasto. Separar as permissões de consulta, cancelamento, liquidação e envio. Se o mesmo administrador controla os serviços, ele ainda pode contornar essa separação.

- Antes da liquidação, cancelar a fatura e verificar o desbloqueio no lado pagador. Cancelamento não é reembolso de fundos já recebidos.
- Depois da liquidação, o operador controla os sats até o pagamento ao comprador. Há risco de custódia e de desvio. Se o envio falhar, manter obrigação pendente, reconciliar pelo identificador original e bloquear nova tentativa enquanto o resultado for incerto. Devolver saldo já recebido exige outra transferência autorizada.
- Um provedor externo com chaves de gasto também poderia desviar fundos ou ficar indisponível. Não delegar chaves a terceiros no MVP. Uma futura proposta de autocustódia precisa demonstrar quem pode gastar, recusar ou recuperar em cada falha, com revisão independente.
- O prazo da fatura e o limite dos HTLCs aceitos são distintos. Antes de instruir pagamento, exigir margem para confirmação, disputa e recuperação abaixo do menor limite aplicável. Sem margem configurada e testada, interromper. Uma disputa não pausa o relógio da rede. Se a reserva expirar após pagamento declarado, manter incidente aberto e não prometer recuperação.

## 3. Invariantes e cenários de abuso

Cada operação registra referência aleatória da negociação, versão do estado, ação, autor autorizado e resultado. Vincular a autorização ao valor, moeda, taxas, destino, versão e prazo. Qualquer alteração exige nova confirmação. O registro transacional privado é separado da telemetria. Nenhum log ou evento de relay serve como fonte de saldo.

| Ameaça | Controle e teste de aceitação | Risco residual |
|---|---|---|
| Fraude por comprovante falso ou destino trocado | #8, #13 · Simular recibo sem crédito e mudança de destino após aceite. Exigir confirmação independente e rejeitar termos alterados. | A contraparte pode mentir. Uma transferência fora da plataforma não é atômica com Lightning. |
| Dois aceites ou liberação duplicada | #8, #7 · Versão condicional no PostgreSQL, chave idempotente por ação e registro durável antes da chamada externa. Repetir callbacks em ordem inversa e reiniciar após o débito. Conferir um único efeito financeiro. | Falha externa ambígua requer reconciliação manual. |
| Indisponibilidade de nó, relay, Redis ou banco | #6, #7, #11 · Desligar cada serviço separadamente. Sem Redis, negar novo login por desafio. Sem banco ou nó, congelar transições financeiras. Sem chat, preservar acesso à disputa por canal autenticado independente. | Atrasos podem consumir a margem da garantia. |
| Chave Nostr perdida ou comprometida | #10 · Revogar sessões, suspender saídas e exigir fator de recuperação previamente cadastrado. Sem fator, não transferir conta por decisão unilateral do suporte. Testar chave antiga após rotação. | Perda definitiva de acesso ou exposição de conversas antigas. Prever tratamento separado para negociações em curso. |
| Conluio de árbitro e contraparte ou operador | #13 · Impedir autoatribuição e decisão pelo participante. Exigir papéis distintos, trilha de revisão independente e testar recusa de dupla aprovação pelo mesmo ator. | Pessoas distintas podem cooperar. Administrador com controle do nó continua sendo parte confiável. |
| Contas falsas e reputação combinada | #14 · Apenas uma avaliação por parte de negociação concluída. Detectar pares recorrentes e exibir amostra. | Contas coordenadas ainda podem fabricar histórico. Não dispensar garantia por reputação. |
| Correlação por relay ou observador da API | #9, #11 · Testar com terceiro sem chaves. Conferir envelopes e amostras de JSON, sem UUID ou conteúdo da conversa. | Volume, horário e IP podem correlacionar usuários. Uma contraparte pode copiar mensagens. |

## 4. Dados e descarte

Prazos máximos propostos para o laboratório, sem pretensão de definir obrigações legais. Preferir dados descartáveis e apagar o ambiente ao fim do teste.

| Destino | Permitido | Descarte e verificação |
|---|---|---|
| Redis de autenticação | Desafio associado à sessão e contadores temporários | Consumir atomicamente na tentativa ou expirar em 60 s. Contadores expiram ao fim da janela configurada. Testar replay e TTL. |
| Relay privado de teste | Somente envelopes NIP-17 com conteúdo sintético cifrado no cliente | Expirar em até 24 h. Verificar ausência por consulta posterior. Não há garantia de apagar cópias externas. |
| Logs, traces, métricas e relatórios de CI | Categoria do evento, resultado, latência, ID aleatório de requisição | Até 7 dias. Injetar marcadores fictícios e verificar saída, arquivos e artefatos, inclusive em falhas. |
| Banco de simulação e trilha de decisões | Referências internas, termos mínimos, transições e decisões | Até 30 dias após encerramento. Revisar casos abertos em 7 dias. Testar expurgo com relógio controlado. |
| Evidências de disputa | Recortes sintéticos voluntários cifrados, acesso limitado ao caso | Remover em até 7 dias após encerramento. Negar acesso após troca de árbitro. |
| Backups de laboratório | Desabilitados por padrão. Para ensaio de restauração, cópia cifrada e isolada | Destruir no fim do ensaio ou em 24 h, o que ocorrer primeiro. Reaplicar expurgos antes de reabrir acesso. |

**Proibido em logs e relays**, inclusive em texto de erro, URL, tags e anexos: seed, nsec, chave JWT, tokens, cookies, desafios, credenciais de nó, preimages, invoices, hashes de pagamento, Pix, CPF, nome, e-mail, dados bancários, comprovantes e evidências. Não incluir chave pública de login ou UUID interno nas tags. Não registrar corpos de mensagens ou endereços IP brutos na telemetria. O envelope cifrado do chat é permitido apenas no relay privado. Não usar dados pessoais reais nem dentro do envelope de teste.

## 5. Critérios para avançar

**Simulação → regtest (#7).** Exigir evidência no PR para cada item. Qualquer falha bloqueia o teste integrado. Testes unitários com simuladores podem continuar.

- [ ] API e nó conferem regtest na inicialização e antes de qualquer operação. Rede desconhecida, indisponível, mainnet ou outra rede interrompe a execução.
- [ ] Carteiras descartáveis, serviços isolados, saída limitada aos destinos locais, sem credenciais reais ou integração bancária. Validar limites por negociação e por sessão, inclusive com limite ausente.
- [ ] #8 comprova autorização, idempotência, exclusão mútua e conservação de saldo, incluindo taxas. Estados incertos nunca liberam pagamento.
- [ ] Exercitar em simulador expiração, disputa, falha entre liquidação e envio, reinício e reconciliação. Demonstrar parada de emergência que bloqueia novos compromissos e preserva consulta e recuperação.
- [ ] Verificar ausência de dados proibidos em logs, banco de evidências, relay e relatórios. Registrar somente resultados sanitizados.

**Regtest → produção (#15). Bloqueado.** Exigir nova decisão formal sobre custódia, revisão independente do código e infraestrutura, resolução dos riscos críticos e altos, validação jurídica e de privacidade, retenção por jurisdição, gestão e rotação de chaves, ensaio de restauração e resposta a incidentes, reconciliação sem diferenças e responsáveis identificados. A aprovação deste documento ou do CI não autoriza fundos reais.

## Referências técnicas

- [NIP-17 · Mensagens privadas](https://github.com/nostr-protocol/nips/blob/master/17.md) e [NIP-44 · Limites da criptografia](https://github.com/nostr-protocol/nips/blob/master/44.md)
- [LND · Contratos de criação, cancelamento e liquidação de faturas](https://github.com/lightningnetwork/lnd/blob/master/lnrpc/invoicesrpc/invoices.proto)
- [OWASP · Dados excluídos de logs](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html#data-to-exclude)
