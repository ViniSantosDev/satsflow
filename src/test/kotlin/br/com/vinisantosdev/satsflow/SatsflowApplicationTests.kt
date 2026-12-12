package br.com.vinisantosdev.satsflow

import br.com.vinisantosdev.satsflow.exception.GlobalExceptionHandler
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.ApplicationContext
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.test.StepVerifier

@SpringBootTest
@ActiveProfiles("test")
class SatsflowApplicationTests {
    companion object {
        private val secret = Base64.getEncoder().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

        @JvmStatic
        @DynamicPropertySource
        fun jwtProperties(properties: DynamicPropertyRegistry) {
            properties.add("app.jwt.secret") { secret }
            properties.add("app.jwt.issuer") { "test-issuer" }
            properties.add("app.jwt.audience") { "test-api" }
        }
    }

    @Test
    fun contextLoadsWithReactiveDatabase(@Autowired db: DatabaseClient) {
        val result = db.sql("SELECT 1").map { row, _ -> row.get(0, Int::class.javaObjectType)!! }.one()
        StepVerifier.create(result)
            .expectNext(1)
            .expectComplete()
            .verify(Duration.ofSeconds(5))
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun unauthorizedRequestsAndErrorsDoNotExposeSensitiveData(
        @Autowired context: ApplicationContext,
        @Autowired handler: GlobalExceptionHandler,
        output: CapturedOutput
    ) {
        val token = "synthetic-token-234"
        val cookie = "synthetic-cookie-567"
        val payment = "synthetic-payment-890"
        WebTestClient.bindToApplicationContext(context).build().post().uri("/api/v1/orders")
            .headers { it.setBearerAuth(token) }
            .cookie("session", cookie)
            .bodyValue(payment)
            .exchange().expectStatus().isUnauthorized

        val exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/orders"))
        val detail = "Bearer $token Cookie: $cookie PIX $payment"
        val response = handler.handleGenericException(RuntimeException(detail), exchange).block()!!
        assertThat(response.statusCode.value()).isEqualTo(500)
        assertThat(response.body!!.message).doesNotContain(token, cookie, payment)
        assertThat(output.all).contains("Internal request failure").doesNotContain(token, cookie, payment)
    }
}
