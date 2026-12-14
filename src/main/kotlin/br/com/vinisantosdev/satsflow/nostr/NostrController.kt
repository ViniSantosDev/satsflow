package br.com.vinisantosdev.satsflow.nostr

import kotlinx.coroutines.reactor.mono
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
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
    private val identities: IdentityService,
    private val redis: ReactiveStringRedisTemplate,
    @Value("\${app.nostr.origin}") private val origin: String
) {
    private val random = SecureRandom()
    private val hex = HexFormat.of()
    private val actions = setOf("verify", "login", "link", "rotate", "recovery-code", "recover")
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
        val requested = exchange.request.headers["X-Nostr-Action"]
        val action = if (requested == null) "verify" else requested.singleOrNull()
        if (action !in actions) return@guarded Mono.just(status(400))
        val session = token()
        val challenge = token()
        redis.opsForValue().setIfAbsent(key(session), "$action:$challenge", TTL).map { stored ->
            if (!stored) return@map status(503)
            exchange.response.addCookie(ResponseCookie.from(COOKIE, session)
                .httpOnly(true).secure(true).sameSite("Strict").path("/").maxAge(TTL).build())
            ResponseEntity.ok(mapOf<String, Any>(
                "url" to "$origin$BASE/$action", "challenge" to challenge,
                "created_at" to Instant.now().epochSecond, "expires_in" to TTL.seconds
            ))
        }
    }

    @PostMapping("/{action:verify|login|link|rotate|recovery-code|recover}")
    fun submit(exchange: ServerWebExchange, @PathVariable action: String): Mono<Reply> = guarded(exchange, action) {
        val session = exchange.request.cookies[COOKIE]?.singleOrNull()?.value
        if (session == null || !session.matches(Regex("[0-9a-f]{64}"))) {
            return@guarded Mono.just(status(401))
        }
        redis.opsForValue().getAndDelete(key(session)).flatMap { stored ->
            if (!stored.startsWith("$action:")) return@flatMap Mono.just(status(401))
            mono { handle(exchange.request.headers, action, stored.substringAfter(':')) }
                .onErrorReturn(IdentityDenied::class.java, status(401))
        }.defaultIfEmpty(status(401))
    }

    private suspend fun handle(headers: HttpHeaders, action: String, challenge: String): Reply {
        val url = "$origin$BASE/$action"
        val now = Instant.now().epochSecond
        fun required(name: String) = headers[name]?.singleOrNull() ?: throw IdentityDenied()
        fun verified(binding: Pair<String, String>? = null) =
            Nip98.verify(required(HttpHeaders.AUTHORIZATION), url, challenge, now, binding)
                ?: throw IdentityDenied()

        when (action) {
            "verify" -> return ResponseEntity.ok(mapOf<String, Any>("pubkey" to verified()))
            "login" -> return ResponseEntity.ok(identities.login(verified()))
            "link" -> {
                val name = required("X-Account-Name")
                val password = required("X-Account-Password")
                if (name.length !in 1..50 || password.toByteArray().size !in 1..72) throw IdentityDenied()
                identities.link(verified("account" to digest(name)), name, password)
            }
            "rotate" -> {
                val replacement = Nip98.verify(required("X-New-Proof"), url, challenge, now)
                    ?: throw IdentityDenied()
                identities.rotate(verified("replacement" to replacement), replacement)
            }
            "recovery-code" -> return ResponseEntity.ok(mapOf<String, Any>(
                "recovery_code" to identities.enroll(verified())
            ))
            "recover" -> {
                val code = required("X-Recovery-Code")
                if (!code.matches(Regex("[0-9a-f]{64}"))) throw IdentityDenied()
                identities.recover(code, verified("recovery" to digest(code)))
            }
            else -> throw IdentityDenied()
        }
        return status(204)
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
