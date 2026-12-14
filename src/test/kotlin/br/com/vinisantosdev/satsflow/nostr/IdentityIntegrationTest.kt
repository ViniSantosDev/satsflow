package br.com.vinisantosdev.satsflow.nostr

import br.com.vinisantosdev.satsflow.SatsflowApplication
import com.fasterxml.jackson.databind.JsonNode
import com.nimbusds.jwt.SignedJWT
import fr.acinq.secp256k1.Secp256k1
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.reactive.context.ReactiveWebServerApplicationContext
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.reactive.server.WebTestClient
import java.security.SecureRandom
import java.time.Duration
import java.util.*
import java.util.concurrent.*

private const val AUTH = "/api/v1/auth/nostr"
private const val COOKIE_NAME = "__Host-satsflow-proof"
private fun newKey() = ByteArray(32).also(SecureRandom()::nextBytes)
private fun publicKey(secret: ByteArray) =
    HexFormat.of().formatHex(Secp256k1.pubkeyCreate(secret).copyOfRange(1, 33))

@EnabledIfEnvironmentVariable(named = "SATSFLOW_TEST_POSTGRES_PORT", matches = "[0-9]+")
@EnabledIfEnvironmentVariable(named = "SATSFLOW_TEST_REDIS_PORT", matches = "[0-9]+")
class IdentityIntegrationTest {
    private val origin = "https://test-${UUID.randomUUID()}.example.org"
    private val jwtKey = Base64.getEncoder().encodeToString(newKey())

    private fun instance(limits: Boolean = false) = SpringApplicationBuilder(SatsflowApplication::class.java)
        .profiles("test").run(
            "--server.port=0", "--server.address=127.0.0.1", "--app.nostr.enabled=true",
            "--app.plans.limits-enabled=$limits",
            "--app.nostr.origin=$origin", "--app.jwt.issuer=test", "--app.jwt.audience=test",
            "--app.jwt.secret=$jwtKey", "--spring.data.redis.host=127.0.0.1",
            "--spring.data.redis.port=${System.getenv("SATSFLOW_TEST_REDIS_PORT")}",
            "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:${System.getenv("SATSFLOW_TEST_POSTGRES_PORT")}/postgres",
            "--spring.r2dbc.username=testuser", "--spring.r2dbc.password=test-only",
            "--spring.sql.init.mode=always",
            "--spring.sql.init.schema-locations=classpath:schema-postgres.sql,classpath:nostr-identity.sql"
        ) as ReactiveWebServerApplicationContext

    private fun client(app: ReactiveWebServerApplicationContext) = WebTestClient.bindToServer()
        .baseUrl("http://127.0.0.1:${app.webServer.port}")
        .defaultHeader("Origin", origin).responseTimeout(Duration.ofSeconds(8)).build()

    private fun action(
        api: WebTestClient, action: String, key: ByteArray, extra: Map<String, String> = emptyMap(),
        binding: List<List<String>> = emptyList(), replacement: ByteArray? = null,
        requested: String = action
    ): WebTestClient.ResponseSpec {
        val start = api.post().uri("$AUTH/challenge").header("X-Nostr-Action", requested)
            .exchange().expectStatus().isOk.expectBody(JsonNode::class.java).returnResult()
        val data = start.responseBody!!
        val cookie = start.responseCookies.getFirst(COOKIE_NAME)!!.value
        val url = "$origin$AUTH/$action"
        fun sign(secret: ByteArray, tags: List<List<String>>) = proof(
            url, data["challenge"].asText(), data["created_at"].asLong(), extra = tags, secret = secret
        )
        return api.post().uri("$AUTH/$action").cookie(COOKIE_NAME, cookie)
            .header("Authorization", sign(key, binding)).headers { headers ->
                extra.forEach { (name, value) -> headers.set(name, value) }
                if (replacement != null) headers.set("X-New-Proof", sign(replacement, emptyList()))
            }.exchange()
    }

    private fun login(api: WebTestClient, key: ByteArray): String {
        val response = action(api, "login", key).expectStatus().isOk
            .expectHeader().valueEquals("Cache-Control", "no-store")
            .expectBody(JsonNode::class.java).returnResult().responseBody!!
        assertEquals(900, response["expires_in"].asInt())
        val token = response["access_token"].asText()
        val claims = SignedJWT.parse(token).jwtClaimsSet
        assertEquals(900000L, claims.expirationTime.time - claims.issueTime.time)
        assertFalse(claims.claims.containsKey("pubkey"))
        return token
    }

    private fun me(api: WebTestClient, token: String) = api.get().uri("/api/v1/session/me")
        .headers { it.setBearerAuth(token) }.exchange()

    @Test
    fun concurrentLoginLogoutExpirationAndSuspension() {
        instance().use { first ->
            instance().use { second ->
                val key = newKey()
                val a = client(first)
                val b = client(second)
                val db = first.getBean(DatabaseClient::class.java)
                action(a, "login", key, requested = "verify").expectStatus().isUnauthorized
                val barrier = CyclicBarrier(2)
                val tokens = Executors.newFixedThreadPool(2).use { pool ->
                    listOf(a, b).map { api ->
                        pool.submit<String> { barrier.await(5, TimeUnit.SECONDS); login(api, key) }
                    }.map { it.get(15, TimeUnit.SECONDS) }
                }
                val claims = tokens.map { SignedJWT.parse(it).jwtClaimsSet }
                assertEquals(claims.first().subject, claims.last().subject)
                assertNotEquals(claims.first().jwtid, claims.last().jwtid)
                val id = UUID.fromString(claims.first().subject)
                val profile = me(b, tokens.first()).expectStatus().isOk.expectBody(JsonNode::class.java)
                    .returnResult().responseBody!!
                assertEquals(setOf("alias"), profile.fieldNames().asSequence().toSet())
                assertTrue(profile["alias"].asText().matches(Regex("sat_[a-f0-9]{24}")))
                val alias = profile["alias"].asText()
                val publicView = a.get().uri("/api/v1/profiles/$alias").exchange().expectStatus().isOk
                    .expectBody(JsonNode::class.java).returnResult().responseBody!!
                assertEquals(profile, publicView)
                b.post().uri("/api/v1/session/logout").exchange().expectStatus().isUnauthorized
                b.post().uri("/api/v1/session/logout").headers { it.setBearerAuth(tokens.first()) }
                    .exchange().expectStatus().isNoContent
                me(a, tokens.first()).expectStatus().isUnauthorized
                me(a, tokens.last()).expectStatus().isOk
                db.sql("UPDATE login_sessions SET expires_at=now() WHERE user_id=:id")
                    .bind("id", id).fetch().rowsUpdated().block()
                me(b, tokens.last()).expectStatus().isUnauthorized
                val live = login(a, key)
                fun active(value: Boolean) = db.sql("UPDATE users SET is_active=:active WHERE id=:id")
                    .bind("id", id).bind("active", value).fetch().rowsUpdated().block()
                active(false)
                a.get().uri("/api/v1/profiles/$alias").exchange().expectStatus().isNotFound
                me(b, live).expectStatus().isUnauthorized
                action(b, "login", key).expectStatus().isUnauthorized
                active(true)
                me(b, live).expectStatus().isUnauthorized
            }
        }
    }

    @Test
    fun existingAccountNeedsPasswordAndCannotBeRelinked() {
        instance().use { app ->
            val api = client(app)
            val key = newKey()
            val username = "legacy-" + UUID.randomUUID()
            val id = UUID.randomUUID()
            val password = UUID.randomUUID().toString()
            val hash = app.getBean(PasswordEncoder::class.java).encode(password)
            app.getBean(DatabaseClient::class.java).sql(
                "INSERT INTO users(id, username, password_hash) VALUES (:id,:name,:hash)"
            ).bind("id", id).bind("name", username).bind("hash", hash).fetch().rowsUpdated().block()
            fun link(secret: ByteArray, pass: String) = action(api, "link", secret,
                mapOf("X-Account-Name" to username, "X-Account-Password" to pass),
                listOf(listOf("account", digest(username))))
            link(key, "incorrect").expectStatus().isUnauthorized
            link(key, password).expectStatus().isNoContent
            link(newKey(), password).expectStatus().isUnauthorized
            assertEquals(id.toString(), SignedJWT.parse(login(api, key)).jwtClaimsSet.subject)
        }
    }

    @Test
    fun rotationRequiresBothSignersAndRollsBackOnConflict() {
        instance().use { app ->
            val api = client(app)
            val old = newKey()
            val other = newKey()
            val next = newKey()
            val token = login(api, old)
            login(api, other)
            fun rotate(target: ByteArray, signer: ByteArray) = action(api, "rotate", old,
                binding = listOf(listOf("replacement", publicKey(target))), replacement = signer)
            rotate(next, other).expectStatus().isUnauthorized
            rotate(other, other).expectStatus().isUnauthorized
            me(api, token).expectStatus().isOk
            rotate(next, next).expectStatus().isNoContent
            me(api, token).expectStatus().isUnauthorized
            action(api, "login", old).expectStatus().isUnauthorized
            assertEquals(SignedJWT.parse(token).jwtClaimsSet.subject, SignedJWT.parse(login(api, next)).jwtClaimsSet.subject)
        }
    }

    @Test
    fun recoveryCodeIsSingleUseAndRevokesAllSessions() {
        instance().use { app ->
            val api = client(app)
            val old = newKey()
            val next = newKey()
            val token = login(api, old)
            val code = action(api, "recovery-code", old).expectStatus().isOk
                .expectBody(JsonNode::class.java).returnResult().responseBody!!["recovery_code"].asText()
            action(api, "recovery-code", old).expectStatus().isUnauthorized
            fun recover(secret: ByteArray, value: String) = action(api, "recover", secret,
                mapOf("X-Recovery-Code" to value), listOf(listOf("recovery", digest(value))))
            recover(next, "0".repeat(64)).expectStatus().isUnauthorized
            recover(next, code).expectStatus().isNoContent
            recover(newKey(), code).expectStatus().isUnauthorized
            me(api, token).expectStatus().isUnauthorized
            action(api, "login", old).expectStatus().isUnauthorized
            assertEquals(SignedJWT.parse(token).jwtClaimsSet.subject, SignedJWT.parse(login(api, next)).jwtClaimsSet.subject)
        }
    }

    @Test
    fun publicBookFiltersPrivacyAndLiveRemoval() {
        instance().use { app ->
            val api = client(app)
            var token = login(api, newKey())
            val path = "/api/v1/orders"
            fun create(amount: Int, method: String, side: String = "SELL") =
                api.post().uri(path).headers { it.setBearerAuth(token) }
                    .bodyValue(mapOf("amountBrl" to amount, "paymentMethod" to method, "type" to side))
                    .exchange().expectStatus().isCreated.expectBody(JsonNode::class.java)
                    .returnResult().responseBody!!["id"].asText()
            val first = create(101, "PIX")
            val second = create(102, "PIX")
            val ted = create(101, "TED")
            create(102, "PIX", "BUY")
            val query = "?type=SELL&paymentMethod=PIX&minBrl=101&maxBrl=102"
            fun page(suffix: String) = api.get().uri(path + query + suffix).exchange()
                .expectStatus().isOk.expectBody(JsonNode::class.java).returnResult().responseBody!!
            val row = page("&size=1")[0]
            assertEquals(second, row["id"].asText())
            assertEquals(first, page("&size=1&page=1")[0]["id"].asText())
            assertEquals(setOf("id", "type", "amountBtc", "pricePerBtc", "status", "createdAt",
                "paymentMethod", "totalBrl", "expiresAt", "quotedAt", "quoteSource", "simulated",
                "premiumPercent", "minBrl", "maxBrl"), row.fieldNames().asSequence().toSet())
            assertTrue(row["simulated"].asBoolean())
            assertEquals("MOCK", row["quoteSource"].asText())
            assertEquals(102, row["minBrl"].asInt())
            assertEquals(102, row["maxBrl"].asInt())
            for (bad in listOf("size=101", "page=-1", "minBrl=2&maxBrl=1", "type=OTHER")) {
                api.get().uri("$path?$bad").exchange().expectStatus().isBadRequest
            }
            val snapshots = api.get().uri("$path/stream$query").exchange().expectStatus().isOk
                .returnResult(String::class.java).responseBody.take(2).toIterable(1).iterator()
            val initial = com.fasterxml.jackson.databind.ObjectMapper().readTree(snapshots.next())
            assertEquals(page(""), initial)
            api.delete().uri("$path/$first").headers { it.setBearerAuth(token) }
                .exchange().expectStatus().isNoContent
            app.getBean(DatabaseClient::class.java)
                .sql("UPDATE orders SET expires_at=now() WHERE id=:id")
                .bind("id", UUID.fromString(second)).then().block()
            assertEquals("[]", snapshots.next())
            assertTrue(page("").isEmpty)
            token = login(api, newKey())
            val buy = create(101, "TED", "BUY")
            val remaining = api.get().uri(path).exchange().expectStatus().isOk
                .expectBody(JsonNode::class.java).returnResult().responseBody!!
            assertTrue(remaining.none { it["id"].asText() in setOf(ted, buy) })
            assertTrue(remaining.any { it["type"].asText() == "BUY" })
            fun activity(auth: String) = api.get().uri("/api/v1/plans/me").headers { it.setBearerAuth(auth) }
                .exchange().expectStatus().isOk.expectBody(JsonNode::class.java).returnResult().responseBody!!
            assertFalse(activity(token)["usage"]["limitsEnabled"].asBoolean())
            assertEquals(0, activity(token)["activity"]["completedTrades"].asInt())
            app.getBean(DatabaseClient::class.java).sql("UPDATE trades SET status='COMPLETED' WHERE buy_order_id=:id")
                .bind("id", UUID.fromString(buy)).then().block()
            assertEquals(101, activity(token)["activity"]["completedVolumeBrl"].asInt())
            assertEquals(0, activity(login(api, newKey()))["activity"]["completedVolumeBrl"].asInt())
        }
    }

    @Test
    fun plansAndConcurrentCapacityAcrossReplicas() {
        instance(true).use { first ->
            instance(true).use { second ->
                val api = client(first)
                val other = client(second)
                val path = "/api/v1/plans"
                api.get().uri(path).exchange().expectStatus().isOk.expectBody()
                    .jsonPath("$.billingEnabled").isEqualTo(false)
                    .jsonPath("$.tradingFeePercent").isEqualTo(0)
                    .jsonPath("$.plans[2].maxOpenOrders").isEqualTo(100)
                api.get().uri("$path/me").exchange().expectStatus().isUnauthorized
                val token = login(api, newKey())
                val peer = login(other, newKey())
                fun profile(auth: String) = api.get().uri("$path/me").headers { it.setBearerAuth(auth) }
                    .exchange().expectStatus().isOk.expectBody(JsonNode::class.java).returnResult().responseBody!!
                val orders = "/api/v1/orders"
                fun create(client: WebTestClient) = client.post().uri(orders).headers { it.setBearerAuth(token) }
                    .bodyValue(mapOf("amountBrl" to 567, "type" to "BUY", "paymentMethod" to "TED")).exchange()
                val order = create(api).expectStatus().isCreated.expectBody(JsonNode::class.java)
                    .returnResult().responseBody!!["id"].asText()
                create(api).expectStatus().isCreated
                val start = CyclicBarrier(2)
                val pool = Executors.newFixedThreadPool(2)
                try {
                    val attempts = listOf(api, other).map { c ->
                        pool.submit<Int> {
                            start.await(5, TimeUnit.SECONDS)
                            create(c).expectBody().returnResult().status.value()
                        }
                    }
                    assertEquals(listOf(201, 409), attempts.map { it.get(15, TimeUnit.SECONDS) }.sorted())
                } finally {
                    pool.shutdownNow()
                }
                assertEquals(0, profile(token)["usage"]["availableSlots"].asInt())
                assertEquals(3, profile(peer)["usage"]["availableSlots"].asInt())
                api.delete().uri("$orders/$order").headers { it.setBearerAuth(token) }.exchange()
                    .expectStatus().isNoContent
                assertEquals(1, profile(token)["usage"]["availableSlots"].asInt())
                val id = UUID.fromString(SignedJWT.parse(token).jwtClaimsSet.subject)
                val db = first.getBean(DatabaseClient::class.java)
                db.sql("INSERT INTO plan_grants VALUES (:id,'PRO',now()+interval '1 day')")
                    .bind("id", id).then().block()
                assertEquals(28, profile(token)["usage"]["availableSlots"].asInt())
                create(other).expectStatus().isCreated
                create(other).expectStatus().isCreated
                db.sql("UPDATE plan_grants SET expires_at=now() WHERE user_id=:id").bind("id", id).then().block()
                val usage = profile(token)["usage"]
                assertEquals("FREE", usage["tier"].asText())
                assertEquals(4, usage["openOrders"].asInt())
                assertEquals(0, usage["availableSlots"].asInt())
                create(other).expectStatus().isEqualTo(409)
                db.sql("UPDATE orders SET expires_at=now() WHERE user_id=:id").bind("id", id).then().block()
                assertEquals(3, profile(token)["usage"]["availableSlots"].asInt())
            }
        }
    }
}
