package br.com.vinisantosdev.satsflow

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.test.context.ActiveProfiles
import reactor.test.StepVerifier
import java.time.Duration

@SpringBootTest
@ActiveProfiles("test")
class SatsflowApplicationTests {

    @Test
    fun contextLoadsWithReactiveDatabase(@Autowired db: DatabaseClient) {
        val result = db.sql("SELECT 1").map { row, _ -> row.get(0, Int::class.javaObjectType)!! }.one()
        StepVerifier.create(result)
            .expectNext(1)
            .expectComplete()
            .verify(Duration.ofSeconds(5))
    }
}
