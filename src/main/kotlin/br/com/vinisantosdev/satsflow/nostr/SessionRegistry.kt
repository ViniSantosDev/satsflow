package br.com.vinisantosdev.satsflow.nostr

import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import reactor.core.publisher.Mono
import java.util.UUID

@Service
class SessionRegistry(private val db: DatabaseClient) {
    fun check(jwt: Jwt): Mono<Jwt> {
        val denied = BadJwtException("Invalid session")
        val jti = runCatching { UUID.fromString(jwt.id) }.getOrNull() ?: return Mono.error(denied)
        return db.sql("""
            SELECT s.jti FROM login_sessions s JOIN users u ON u.id=s.user_id
            WHERE s.jti=:jti AND s.user_id=:id AND s.expires_at > CURRENT_TIMESTAMP AND u.is_active IS TRUE
        """).bind("jti", jti).bind("id", UUID.fromString(jwt.subject))
            .map { _, _ -> jwt }.one().switchIfEmpty(Mono.error(denied)).onErrorMap { denied }
    }

    fun logout(jwt: Jwt) = db.sql("DELETE FROM login_sessions WHERE jti=:jti AND user_id=:id")
        .bind("jti", UUID.fromString(jwt.id)).bind("id", UUID.fromString(jwt.subject))
        .fetch().rowsUpdated().then()

    fun publicProfile(alias: String) =
        db.sql("SELECT public_alias FROM users WHERE public_alias=:alias AND is_active IS TRUE")
            .bind("alias", alias).map { row, _ -> mapOf("alias" to row.get("public_alias", String::class.java)!!) }.one()

    fun profile(id: UUID) = db.sql("SELECT public_alias FROM users WHERE id=:id AND is_active IS TRUE")
        .bind("id", id).map { row, _ -> mapOf("alias" to row.get("public_alias", String::class.java)!!) }.one()
}
