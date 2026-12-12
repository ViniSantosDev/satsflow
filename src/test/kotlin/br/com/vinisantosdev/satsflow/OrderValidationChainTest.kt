package br.com.vinisantosdev.satsflow

import br.com.vinisantosdev.satsflow.dto.CreateOrderRequest
import br.com.vinisantosdev.satsflow.dto.toDomain
import br.com.vinisantosdev.satsflow.enuns.OrderType
import br.com.vinisantosdev.satsflow.enuns.PaymentMethod
import br.com.vinisantosdev.satsflow.usecase.OrderValidationChain
import org.junit.jupiter.api.Test
import reactor.test.StepVerifier
import java.math.BigDecimal
import java.util.UUID

class OrderValidationChainTest {
    private val validator = OrderValidationChain().build()
    private val order = CreateOrderRequest(BigDecimal("100"), OrderType.BUY, PaymentMethod.PIX)
        .toDomain(UUID.randomUUID(), BigDecimal("100000"))

    @Test
    fun acceptsPositiveAmountAndQuote() {
        StepVerifier.create(validator.validate(order)).expectNext(order).verifyComplete()
    }

    @Test
    fun rejectsZeroAmount() {
        StepVerifier.create(validator.validate(order.copy(amountBtc = BigDecimal.ZERO)))
            .verifyError(IllegalArgumentException::class.java)
    }

    @Test
    fun rejectsNegativeQuote() {
        StepVerifier.create(validator.validate(order.copy(pricePerBtc = BigDecimal("-1"))))
            .verifyError(IllegalArgumentException::class.java)
    }
}
