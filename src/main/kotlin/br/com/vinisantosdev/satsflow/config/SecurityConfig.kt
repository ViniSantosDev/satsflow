package br.com.vinisantosdev.satsflow.config

import br.com.vinisantosdev.satsflow.nostr.SessionRegistry
import java.time.Duration
import java.util.Base64
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import reactor.core.publisher.Mono
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder
import org.springframework.security.web.server.SecurityWebFilterChain

@Configuration
class SecurityConfig(
    @Value("\${app.jwt.secret}") private val jwtSecret: String,
    @Value("\${app.jwt.issuer}") private val issuer: String,
    @Value("\${app.jwt.audience}") private val audience: String,
) {

    @Bean
    fun securityFilterChain(
        http: ServerHttpSecurity,
        sessions: SessionRegistry,
        @Value("\${app.nostr.enabled:false}") enabled: Boolean
    ): SecurityWebFilterChain =
        http
            .csrf { it.disable() }
            .authorizeExchange { auth ->
                auth
                    // Endpoints públicos
                    .pathMatchers(HttpMethod.POST, "/api/v1/auth/nostr/*").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/v1/profiles/*").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/v1/plans").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/v1/orders").permitAll()
                    .pathMatchers(HttpMethod.GET, "/api/v1/orders/stream").permitAll()
                    .pathMatchers("/actuator/health", "/actuator/info").permitAll()
                    // Tudo mais requer autenticação
                    .anyExchange().authenticated()
            }
            .oauth2ResourceServer { oauth2 ->
                oauth2.jwt { jwt ->
                    val decoder = jwtDecoder()
                    jwt.jwtDecoder { token ->
                        decoder.decode(token).flatMap { verified ->
                            val issuedHere = verified.claims["token_use"] == "nostr-session"
                            when {
                                enabled && issuedHere -> sessions.check(verified)
                                !enabled && !issuedHere -> Mono.just(verified)
                                else -> Mono.error(BadJwtException("Invalid session"))
                            }
                        }
                    }
                }
            }
            .build()

    @Bean
    fun jwtDecoder(): ReactiveJwtDecoder {
        require(issuer.isNotBlank() && issuer == issuer.trim()) { "Configure APP_JWT_ISSUER" }
        require(audience.isNotBlank() && audience == audience.trim()) { "Configure APP_JWT_AUDIENCE" }
        val bytes = try {
            Base64.getDecoder().decode(jwtSecret)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("APP_JWT_SECRET must use Base64")
        }
        require(bytes.size >= 32 && bytes.any { it != bytes.first() }) {
            "APP_JWT_SECRET requires at least 32 random bytes encoded in Base64"
        }

        val claims = OAuth2TokenValidator<Jwt> { token ->
            val subject = token.subject.orEmpty()
            val valid = token.expiresAt != null &&
                token.getClaimAsString("iss") == issuer &&
                token.audience.orEmpty().contains(audience) &&
                runCatching { UUID.fromString(subject).toString().equals(subject, ignoreCase = true) }.getOrDefault(false)
            if (valid) OAuth2TokenValidatorResult.success()
            else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token"))
        }
        return NimbusReactiveJwtDecoder.withSecretKey(SecretKeySpec(bytes, "HmacSHA256"))
            .macAlgorithm(MacAlgorithm.HS256)
            .build()
            .apply {
                setJwtValidator(DelegatingOAuth2TokenValidator(JwtTimestampValidator(Duration.ZERO), claims))
            }
    }

    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()
}

