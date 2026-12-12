package br.com.vinisantosdev.satsflow.nostr

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import java.net.URI
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.HexFormat

private const val BASE = "/api/v1/auth/nostr"
private const val COOKIE = "__Host-satsflow-proof"
private val TTL = Duration.ofSeconds(60)
private typealias Reply = ResponseEntity<Map<String, Any>>

@RestController
@RequestMapping(BASE)
@ConditionalOnProperty("app.nostr.enabled", havingValue = "true")
class NostrController(
    private val redis: ReactiveStringRedisTemplate,
    @Value("\${app.nostr.origin}") private val origin: String
) {
    private val random = SecureRandom()
    private val hex = HexFormat.of()
    private val verifyUrl = "$origin$BASE/verify"
    private val rateLimit = RedisScript.of(
        """
        local count = redis.call('INCR', KEYS[1])
        if count == 1 then redis.call('EXPIRE', KEYS[1], 60) end
        return count
        """.trimIndent(), Long::class.javaObjectType
    )

    init {
        val uri = URI(origin)
        require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
            uri.rawPath == "" && uri.rawQuery == null && uri.rawFragment == null &&
            uri.port != 443 && (uri.port == -1 || uri.port in 1..65535) &&
            origin == origin.lowercase() && origin == uri.toASCIIString() &&
            !uri.rawAuthority.endsWith(":")) { "Configure APP_NOSTR_ORIGIN as a canonical HTTPS origin" }
    }

    private fun token() = hex.formatHex(ByteArray(32).also(random::nextBytes))
    private fun hash(value: String) = hex.formatHex(sha256(value.toByteArray()))
    private fun key(session: String) = "nostr:proof:" + hash("$origin|$session")
    private fun status(code: Int): Reply = ResponseEntity.status(code).build()

    @PostMapping("/challenge")
    fun challenge(exchange: ServerWebExchange): Mono<Reply> = guarded(exchange, "challenge") {
        val session = token()
        val challenge = token()
        redis.opsForValue().setIfAbsent(key(session), challenge, TTL).map { stored ->
            if (!stored) return@map status(503)
            exchange.response.addCookie(ResponseCookie.from(COOKIE, session)
                .httpOnly(true).secure(true).sameSite("Strict").path("/").maxAge(TTL).build())
            ResponseEntity.ok(mapOf<String, Any>(
                "url" to verifyUrl, "challenge" to challenge,
                "created_at" to Instant.now().epochSecond, "expires_in" to TTL.seconds
            ))
        }
    }

    @PostMapping("/verify")
    fun verify(exchange: ServerWebExchange): Mono<Reply> = guarded(exchange, "verify") {
        val session = exchange.request.cookies[COOKIE]?.singleOrNull()?.value
        if (session == null || !session.matches(Regex("[0-9a-f]{64}"))) {
            return@guarded Mono.just(status(401))
        }
        // One atomic GETDEL across replicas, including for invalid signatures.
        redis.opsForValue().getAndDelete(key(session)).flatMap { challenge ->
            val header = exchange.request.headers[HttpHeaders.AUTHORIZATION]?.singleOrNull().orEmpty()
            Mono.fromCallable {
                val pubkey = Nip98.verify(header, verifyUrl, challenge, Instant.now().epochSecond)
                if (pubkey == null) status(401) else ResponseEntity.ok(mapOf<String, Any>("pubkey" to pubkey))
            }.subscribeOn(Schedulers.parallel())
        }.defaultIfEmpty(status(401))
    }

    private fun guarded(exchange: ServerWebExchange, action: String, work: () -> Mono<Reply>): Mono<Reply> {
        val request = exchange.request
        exchange.response.headers.cacheControl = "no-store"
        if (request.headers[HttpHeaders.ORIGIN]?.singleOrNull() != origin) return Mono.just(status(403))
        if (request.uri.rawPath != "$BASE/$action" || request.uri.rawQuery != null ||
            request.headers.contentLength > 0 || request.headers.containsKey(HttpHeaders.TRANSFER_ENCODING)) {
            return Mono.just(status(400))
        }
        val peer = request.remoteAddress?.address?.hostAddress ?: return Mono.just(status(403))
        val bucket = "nostr:rate:$action:" + hash("$origin|$peer")
        return request.body.map { buffer ->
            val present = buffer.readableByteCount() > 0
            DataBufferUtils.release(buffer)
            present
        }.any { it }.flatMap { present ->
            if (present) return@flatMap Mono.just(status(400))
            redis.execute(rateLimit, listOf(bucket)).single().flatMap { attempts ->
                if (attempts > 10) Mono.just(status(429)) else work()
            }
        }.timeout(Duration.ofSeconds(3))
            .defaultIfEmpty(status(503))
            .onErrorReturn(status(503))
    }
}
