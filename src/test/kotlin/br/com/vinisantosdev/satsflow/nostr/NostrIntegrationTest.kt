package br.com.vinisantosdev.satsflow.nostr

import br.com.vinisantosdev.satsflow.SatsflowApplication
import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.reactive.context.ReactiveWebServerApplicationContext
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.http.ResponseCookie
import org.springframework.test.web.reactive.server.WebTestClient
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val ROOT = "/api/v1/auth/nostr"
private const val SESSION = "__Host-satsflow-proof"

@EnabledIfEnvironmentVariable(named = "SATSFLOW_TEST_REDIS_PORT", matches = "[0-9]+")
class NostrIntegrationTest {
    private val origin = "https://test-${UUID.randomUUID()}.example.org"
    private val port = System.getenv("SATSFLOW_TEST_REDIS_PORT")
    private val secret = Base64.getEncoder().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

    private fun instance(redisPort: String) = SpringApplicationBuilder(SatsflowApplication::class.java)
        .profiles("test").run(
            "--server.port=0", "--server.address=127.0.0.1", "--app.nostr.enabled=true",
            "--app.nostr.origin=$origin", "--app.jwt.issuer=test", "--app.jwt.audience=test",
            "--app.jwt.secret=$secret", "--spring.data.redis.host=127.0.0.1",
            "--spring.data.redis.port=$redisPort", "--spring.data.redis.connect-timeout=500ms"
        ) as ReactiveWebServerApplicationContext

    private fun client(app: ReactiveWebServerApplicationContext) = WebTestClient.bindToServer()
        .baseUrl("http://127.0.0.1:${app.webServer.port}$ROOT")
        .defaultHeader("Origin", origin).responseTimeout(Duration.ofSeconds(8)).build()

    private fun issue(client: WebTestClient): Pair<ResponseCookie, String> {
        val result = client.post().uri("/challenge").exchange().expectStatus().isOk
            .expectHeader().valueEquals("Cache-Control", "no-store")
            .expectBody(JsonNode::class.java).returnResult()
        val cookie = result.responseCookies.getFirst(SESSION)!!
        assertTrue(cookie.isHttpOnly && cookie.isSecure && cookie.sameSite == "Strict")
        assertEquals(Duration.ofSeconds(60), cookie.maxAge)
        val body = result.responseBody!!
        assertEquals("$origin$ROOT/verify", body["url"].asText())
        assertEquals(60, body["expires_in"].asInt())
        return cookie to proof(body["url"].asText(), body["challenge"].asText(), body["created_at"].asLong())
    }

    private fun submit(client: WebTestClient, session: String, signed: String) =
        client.post().uri("/verify").cookie(SESSION, session).header("Authorization", signed)
            .exchange().expectBody(JsonNode::class.java).returnResult()

    @Test
    fun oneWinnerAcrossTwoApplicationsSharingRedis() {
        instance(port).use { first ->
            instance(port).use { second ->
                val a = client(first)
                val b = client(second)
                a.post().uri("/challenge").headers { it.set("Origin", "https://other.example.org") }
                    .exchange().expectStatus().isForbidden
                a.post().uri("/challenge").bodyValue("unexpected").exchange().expectStatus().isBadRequest
                val (cookie, signed) = issue(a)
                val redis = first.getBean(ReactiveStringRedisTemplate::class.java)
                val key = "nostr:proof:" + HexFormat.of().formatHex(sha256("$origin|${cookie.value}".toByteArray()))
                assertTrue(redis.getExpire(key).block()!!.seconds in 1..60)
                assertEquals(401, submit(b, "0".repeat(64), signed).status.value())
                val barrier = CyclicBarrier(2)
                val results = Executors.newFixedThreadPool(2).use { pool ->
                    listOf(a, b).map { client ->
                        CompletableFuture.supplyAsync({
                            barrier.await(5, TimeUnit.SECONDS)
                            submit(client, cookie.value, signed)
                        }, pool)
                    }.map { it.get(15, TimeUnit.SECONDS) }
                }
                assertEquals(listOf(200, 401), results.map { it.status.value() }.sorted())
                val success = results.single { it.status.value() == 200 }
                assertEquals(setOf("pubkey"), success.responseBody!!.fieldNames().asSequence().toSet())
                assertTrue(success.responseCookies.isEmpty())
                assertEquals(false, redis.hasKey(key).block())

                val (other, valid) = issue(b)
                assertEquals(401, submit(a, other.value, "Nostr invalid").status.value())
                assertEquals(401, submit(b, other.value, valid).status.value())
                val (expired, lateProof) = issue(a)
                val expiredKey = "nostr:proof:" + HexFormat.of().formatHex(
                    sha256("$origin|${expired.value}".toByteArray())
                )
                assertEquals(true, redis.expireAt(expiredKey, java.time.Instant.ofEpochSecond(1)).block())
                assertEquals(401, submit(b, expired.value, lateProof).status.value())

                repeat(7) { issue(a) }
                b.post().uri("/challenge").exchange().expectStatus().isEqualTo(429)
                repeat(4) { assertEquals(401, submit(a, cookie.value, signed).status.value()) }
                assertEquals(429, submit(b, cookie.value, signed).status.value())
            }
        }
    }

    @Test
    fun unavailableRedisDoesNotGrantAccess() {
        instance("1").use { app ->
            val api = client(app)
            api.post().uri("/challenge").exchange().expectStatus().isEqualTo(503)
            assertEquals(503, submit(api, "a".repeat(64), "Nostr invalid").status.value())
        }
    }
}
