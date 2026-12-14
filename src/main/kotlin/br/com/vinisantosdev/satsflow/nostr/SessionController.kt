package br.com.vinisantosdev.satsflow.nostr

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.ResponseEntity
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@ConditionalOnProperty("app.nostr.enabled", havingValue = "true")
@RequestMapping("/api/v1")
class SessionController(private val sessions: SessionRegistry) {
    @GetMapping("/session/me")
    fun profile(@AuthenticationPrincipal jwt: Jwt) = sessions.profile(UUID.fromString(jwt.subject))

    @GetMapping("/profiles/{alias}")
    fun publicProfile(@PathVariable alias: String) = sessions.publicProfile(alias)
        .map { ResponseEntity.ok(it) }.defaultIfEmpty(ResponseEntity.notFound().build())

    @PostMapping("/session/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(@AuthenticationPrincipal jwt: Jwt) = sessions.logout(jwt)
}
