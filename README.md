# Satsflow - P2P Bitcoin Trading Platform

> **MVP em simulação.** Use apenas dados fictícios. Consulte o [modelo de ameaças e limites de custódia](docs/modelo-de-ameacas.md) antes de integrar pagamentos.

Uma plataforma de trading peer-to-peer de Bitcoin em tempo real com chat integrado, desenvolvida em **Kotlin** com **Spring Boot 3.5** usando programação reativa.

## 🎯 Objetivo
Facilitar a negociação de Bitcoin entre usuários (vendedores e compradores) com criação de ordens, busca de preços em tempo real e chat instantâneo.

## 🛠️ Stack Tecnológico
- **Kotlin** + **Spring Boot 3.5** - Framework principal
- **Spring WebFlux** - API reativa e não-bloqueante
- **R2DBC + PostgreSQL** - Banco de dados reativo
- **Redis** - Cache e pub/sub para mensagens
- **WebSocket** - Comunicação bidirecional em tempo real
- **Kotlin Coroutines** - Programação assíncrona

## 📊 Fluxo Principal

```
1. POST /orders
   → Comprador cria ordem de venda
   → Sistema busca preço BTC atual
   → Ordem salva no banco de dados

2. GET /orders/stream
   → Vendedor recebe ordens em tempo real via SSE
   
3. POST /orders/{id}/accept
   → Vendedor aceita a ordem
   → Status muda para MATCHED
   → Redis notifica as partes
   
4. WS /chat/{orderId}
   → Chat abre entre as partes
   → Histórico de mensagens carregado
   → Mensagens em tempo real via Redis pub/sub
```

## 🗂️ Arquitetura do Projeto

```
src/main/kotlin/br/com/vinisantosdev/satsflow/
├── domain/              # Modelos de dados
│   ├── Order.kt
│   ├── User.kt
│   └── ChatMessage.kt
├── repository/          # Acesso a dados (R2DBC)
│   ├── OrderRepository.kt
│   └── ChatMessageRepository.kt
├── service/             # Lógica de negócio
│   ├── OrderService.kt
│   ├── ChatService.kt
│   └── BitcoinPriceService.kt
└── web/                 # Rotas e handlers
    ├── Router.kt
    ├── OrderHandler.kt
    └── ChatWebSocketHandler.kt
```

## Build e testes do backend

Use o JDK 21 na branch `develop`. O wrapper baixa o Gradle na primeira execução e verifica o SHA-256 da distribuição. Não é necessário instalar o Gradle separadamente.

```bash
git clone --branch develop https://github.com/ViniSantosDev/satsflow.git
cd satsflow
./gradlew clean test
```

No PowerShell, use `.\gradlew.bat clean test`. O teste de inicialização usa o perfil `test`, uma chave efêmera e H2 em memória via R2DBC. A consulta `SELECT 1` verifica a conexão reativa. A suíte padrão não exige PostgreSQL, Redis ou credenciais externas e não valida o esquema de produção nem as operações do Redis.

O workflow [Backend](.github/workflows/backend.yml) executa o mesmo comando nos PRs para `develop` e nos pushes nessa branch. Abra `build/reports/tests/test/index.html` localmente ou baixe o artefato `backend-tests` no GitHub Actions.

## 🚀 Como Começar

### Pré-requisitos
- Java 21+
- PostgreSQL 12+
- Redis 6+

### Instalação e Execução

1. **Clone o repositório**
   ```bash
   git clone --branch develop https://github.com/ViniSantosDev/satsflow.git
   cd satsflow
   ```

2. **Configure o banco de dados**
   - PostgreSQL rodando em `localhost:5432`
   - Redis rodando em `localhost:6379`
   - Confira o banco e o usuário de `application-dev.yml` para execução local.

3. **Configure o JWT e execute a aplicação**

   A aplicação exige três variáveis em todos os perfis. Exemplo para uma sessão local em Bash com OpenSSL:

   ```bash
   export SPRING_PROFILES_ACTIVE=dev
   export APP_JWT_SECRET="$(openssl rand -base64 32)"
   export APP_JWT_ISSUER=satsflow-dev
   export APP_JWT_AUDIENCE=satsflow-api
   ```

   Em produção, injete uma chave exclusiva pelo gerenciador de segredos e defina emissor e audiência próprios. Use pelo menos 32 bytes aleatórios em Base64 padrão. Substitua eventuais chaves anteriores. Trocar a chave invalida tokens existentes. Não grave credenciais no repositório. O Compose lê `.env`, enquanto o comando abaixo usa o ambiente do terminal.

   O backend valida HS256, exige `exp` futuro, `iss` exato, `aud` contendo a audiência configurada e `sub` no formato UUID. Respeita `nbf` quando presente, sem tolerância de relógio. Mantenha os relógios sincronizados. Com Nostr ativo, o serviço emite tokens de sessão de 15 minutos. A antiga variável `APP_JWT_EXPIRATION` não controla a validade.

   ```bash
   ./gradlew bootRun
   ```

A aplicação estará disponível em `http://localhost:8080`

## Login Nostr no WebFlux

Veja [identidade e sessões](docs/identidade-nostr.md) para migração PostgreSQL, login NIP-07, vínculo de conta antiga, logout e recuperação. O CI usa PostgreSQL 16 e Redis 7. Para executar a suíte completa, use as duas variáveis de teste indicadas no guia.

A [verificação NIP-98](docs/nostr-webflux.md) é opcional. Para executar também os testes de integração, disponibilize um Redis 6.2+ de teste no loopback e use `SATSFLOW_TEST_REDIS_PORT=6379 ./gradlew clean test`. O CI fornece Redis 7. Sem essa variável, os testes de integração Nostr ficam desativados.

## 📚 Referência de Documentação

* [Official Gradle documentation](https://docs.gradle.org)
* [Spring Boot Gradle Plugin Reference Guide](https://docs.spring.io/spring-boot/3.5.10/gradle-plugin)
* [Coroutines section of the Spring Framework Documentation](https://docs.spring.io/spring-framework/reference/6.2.15/languages/kotlin/coroutines.html)
* [Spring Data R2DBC](https://docs.spring.io/spring-boot/3.5.10/reference/data/sql.html#data.sql.r2dbc)
* [Spring WebFlux Documentation](https://spring.io/projects/spring-webflux)
* [R2DBC Homepage](https://r2dbc.io)
* [Accessing data with R2DBC](https://spring.io/guides/gs/accessing-data-r2dbc/)

### Livro de ofertas de teste

Reaplique `src/main/resources/schema-postgres.sql` no PostgreSQL antes de usar o livro. As linhas antigas sem lado e forma de pagamento continuam no banco e ficam fora da listagem. Use UTC. O ambiente de desenvolvimento exige aplicação manual.

`GET /api/v1/orders?type=SELL&paymentMethod=PIX&minBrl=100&maxBrl=500&page=0&size=20` retorna um array ordenado por criação e ID decrescentes. Filtros opcionais incluem BUY ou SELL, PIX, TED ou BANK_TRANSFER e total em reais com extremos inclusivos. A página começa em 0 (até 10000), com 20 itens por padrão (1 a 100). Novas ordens podem deslocar páginas.

`GET /api/v1/orders/stream` aceita os mesmos parâmetros. **Mudança de contrato** — substitua a página inteira a cada evento SSE `snapshot`, inclusive ao receber `[]`. A primeira consulta é imediata e as próximas ocorrem cinco segundos após a anterior, por conexão. Ao reconectar, use o novo snapshot.

Ofertas de valor fixo expiram em uma hora. Os limites são iguais ao total. A cotação é simulada (MOCK, simulated=true), registrada na criação em quotedAt e sem prêmio. Não use para operações reais.

### Planos experimentais e atividade privada

Reaplique `src/main/resources/schema-postgres.sql` antes de iniciar o piloto. Não há cobrança nem taxa de negociação. Os preços em reais são hipóteses para validação.

- `GET /api/v1/plans` retorna o catálogo público Free (R$ 0, 3 ofertas), PRO (R$ 29,90/mês, 30) e Business (R$ 99,90/mês, 100).
- `GET /api/v1/plans/me` exige Bearer e retorna uso, validade e quantidade e volume bruto em BRL de negócios COMPLETED do titular, acumulados desde o início. Volume inclui compras e vendas e não representa lucro.
- Por padrão, `availableSlots` é nulo e os limites comerciais estão desligados. Para testar, defina `APP_PLANS_LIMITS_ENABLED=true` em todas as réplicas. O limite de frequência de requisições continua independente.
- Para testar um plano, o operador insere na tabela plan_grants o user_id de teste, tier PRO ou BUSINESS e expires_at futuro. Remover a linha ou deixar o prazo vencer restaura Free. Não há endpoint público de ativação.
- As ofertas OPEN ainda válidas ocupam vagas. Sem vaga, a criação retorna HTTP 409. O rebaixamento preserva ofertas existentes. Cancelamento, match e expiração liberam vagas. O controle requer PostgreSQL em READ COMMITTED.
