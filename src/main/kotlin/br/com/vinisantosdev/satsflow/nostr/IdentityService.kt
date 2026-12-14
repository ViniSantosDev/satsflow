package br.com.vinisantosdev.satsflow.nostr

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.withContext
import org.springframework.beans.factory.annotation.Value
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.HexFormat
import java.util.UUID

internal class IdentityDenied : RuntimeException()
internal fun digest(value: String) = HexFormat.of().formatHex(sha256(value.toByteArray()))

@Service
class IdentityService(
    private val db: DatabaseClient,
    private val passwords: PasswordEncoder,
    @Value("\${app.jwt.secret}") secret: String,
    @Value("\${app.jwt.issuer}") private val issuer: String,
    @Value("\${app.jwt.audience}") private val audience: String
) {
    private val key = Base64.getDecoder().decode(secret)
    private val random = SecureRandom()
    private val dummyHash by lazy { passwords.encode(UUID.randomUUID().toString()) }

    private suspend fun DatabaseClient.GenericExecuteSpec.userId() =
        map { row, _ -> row.get("user_id", UUID::class.java)!! }.one().awaitSingleOrNull()
            ?: throw IdentityDenied()

    private suspend fun requireActive(id: UUID) {
        db.sql("SELECT id AS user_id FROM users WHERE id=:id AND is_active IS TRUE FOR UPDATE")
            .bind("id", id).userId()
    }

    @Transactional
    suspend fun login(pubkey: String): Map<String, Any> {
        val candidate = UUID.randomUUID()
        // The unique constraint serializes first logins, even on separate WebFlux instances.
        val id = db.sql("""
            INSERT INTO nostr_keys(pubkey, user_id) VALUES (:pubkey, :candidate)
            ON CONFLICT (pubkey) DO UPDATE SET pubkey = EXCLUDED.pubkey
            WHERE nostr_keys.active RETURNING user_id
        """).bind("pubkey", pubkey).bind("candidate", candidate).userId()
        if (id == candidate) {
            db.sql("INSERT INTO users(id, username) VALUES (:id, :name)")
                .bind("id", id).bind("name", "nostr-" + UUID.randomUUID()).fetch().rowsUpdated().awaitSingle()
        }
        requireActive(id)
        val jti = UUID.randomUUID()
        val now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val expiry = now.plusSeconds(900)
        db.sql("DELETE FROM login_sessions WHERE user_id=:id AND expires_at <= CURRENT_TIMESTAMP")
            .bind("id", id).fetch().rowsUpdated().awaitSingle()
        db.sql("INSERT INTO login_sessions(jti, user_id, expires_at) VALUES (:jti, :id, :expiry)")
            .bind("jti", jti).bind("id", id).bind("expiry", expiry).fetch().rowsUpdated().awaitSingle()
        val claims = JWTClaimsSet.Builder().subject(id.toString()).jwtID(jti.toString())
            .claim("token_use", "nostr-session")
            .issuer(issuer).audience(audience).issueTime(Date.from(now)).expirationTime(Date.from(expiry)).build()
        val jwt = SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims)
        jwt.sign(MACSigner(key))
        return mapOf("access_token" to jwt.serialize(), "token_type" to "Bearer", "expires_in" to 900)
    }

    @Transactional
    suspend fun link(pubkey: String, username: String, password: String) {
        val account = db.sql("""
            SELECT id, password_hash FROM users
            WHERE username=:name AND is_active IS TRUE AND password_hash IS NOT NULL
        """).bind("name", username).map { row, _ ->
            row.get("id", UUID::class.java)!! to row.get("password_hash", String::class.java)!!
        }.one().awaitSingleOrNull()
        val matches = withContext(Dispatchers.Default) { passwords.matches(password, account?.second ?: dummyHash) }
        if (!matches || account == null) throw IdentityDenied()
        db.sql("SELECT id AS user_id FROM users WHERE id=:id AND password_hash=:hash AND is_active IS TRUE FOR UPDATE")
            .bind("id", account.first).bind("hash", account.second).userId()
        bindUnusedKey(account.first, pubkey)
        revokeAll(account.first)
    }

    private suspend fun bindUnusedKey(id: UUID, pubkey: String) {
        db.sql("""
            INSERT INTO nostr_keys(pubkey, user_id) VALUES (:key, :id)
            ON CONFLICT DO NOTHING RETURNING user_id
        """).bind("key", pubkey).bind("id", id).userId()
    }

    private suspend fun owner(pubkey: String): UUID {
        val id = db.sql("SELECT user_id FROM nostr_keys WHERE pubkey=:key AND active FOR UPDATE")
            .bind("key", pubkey).userId()
        requireActive(id)
        return id
    }

    @Transactional
    suspend fun enroll(pubkey: String): String {
        val id = owner(pubkey)
        val code = HexFormat.of().formatHex(ByteArray(32).also(random::nextBytes))
        db.sql("""
            UPDATE users SET recovery_digest=:digest
            WHERE id=:id AND recovery_digest IS NULL RETURNING id AS user_id
        """).bind("digest", digest(code)).bind("id", id).userId()
        return code
    }

    @Transactional
    suspend fun rotate(current: String, replacement: String) {
        replace(owner(current), replacement)
    }

    @Transactional
    suspend fun recover(code: String, replacement: String) {
        val hash = digest(code)
        val id = db.sql("""
            SELECT k.user_id FROM nostr_keys k JOIN users u ON k.user_id=u.id
            WHERE k.active AND u.recovery_digest=:hash FOR UPDATE OF k
        """).bind("hash", hash).userId()
        requireActive(id)
        db.sql("SELECT id AS user_id FROM users WHERE id=:id AND recovery_digest=:hash")
            .bind("id", id).bind("hash", hash).userId()
        replace(id, replacement)
    }

    private suspend fun replace(id: UUID, replacement: String) {
        db.sql("UPDATE nostr_keys SET active=false WHERE user_id=:id AND active RETURNING user_id")
            .bind("id", id).userId()
        bindUnusedKey(id, replacement)
        db.sql("UPDATE users SET recovery_digest=NULL WHERE id=:id").bind("id", id)
            .fetch().rowsUpdated().awaitSingle()
        revokeAll(id)
    }

    private suspend fun revokeAll(id: UUID) {
        db.sql("DELETE FROM login_sessions WHERE user_id=:id").bind("id", id).fetch().rowsUpdated().awaitSingle()
    }
}
