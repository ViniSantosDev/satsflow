package br.com.vinisantosdev.satsflow

import br.com.vinisantosdev.satsflow.config.SecurityConfig
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.security.oauth2.jwt.JwtException
import reactor.test.StepVerifier
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.UUID

class JwtSecurityTest {
    private val key = ByteArray(64).also(SecureRandom()::nextBytes)
    private val encoded = Base64.getEncoder().encodeToString(key)
    private val decoder = SecurityConfig(encoded, "local", "api").jwtDecoder()
    private val subject = UUID.randomUUID().toString()

    private fun signed(case: String = "valid"): String {
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder().apply {
            if (case != "missing-iss") issuer(if (case == "iss") "other" else "local")
            if (case != "missing-aud") audience(if (case == "aud") listOf("api2") else listOf("other", "api"))
            if (case != "missing-sub") subject(if (case == "sub") "invalid" else subject)
            if (case != "missing-exp") expirationTime(Date.from(now.plusSeconds(if (case == "expired") -5 else 300)))
            if (case == "future") notBeforeTime(Date.from(now.plusSeconds(30)))
        }.build()
        val algorithm = if (case == "algorithm") JWSAlgorithm.HS512 else JWSAlgorithm.HS256
        return SignedJWT(JWSHeader(algorithm), claims).apply {
            sign(MACSigner(if (case == "signature") key.reversedArray() else key))
        }.serialize()
    }

    @Test
    fun acceptsValidTokenWithMultipleAudiences() {
        StepVerifier.create(decoder.decode(signed()).map { it.subject })
            .expectNext(subject)
            .verifyComplete()
    }

    @ParameterizedTest
    @ValueSource(strings = ["expired", "missing-exp", "future", "iss", "missing-iss", "aud",
        "missing-aud", "sub", "missing-sub", "signature", "algorithm"])
    fun rejectsInvalidToken(case: String) {
        StepVerifier.create(decoder.decode(signed(case))).verifyError(JwtException::class.java)
    }

    @Test
    fun invalidSettingsPreventDecoderCreation() {
        for (secret in listOf("", "bad format!", "AQID", Base64.getEncoder().encodeToString(ByteArray(32)))) {
            assertThrows<IllegalArgumentException> { SecurityConfig(secret, "local", "api").jwtDecoder() }
        }
        assertThrows<IllegalArgumentException> { SecurityConfig(encoded, "", "api").jwtDecoder() }
        assertThrows<IllegalArgumentException> { SecurityConfig(encoded, "local", " ").jwtDecoder() }
    }
}
