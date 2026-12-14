package br.com.vinisantosdev.satsflow.dto


import br.com.vinisantosdev.satsflow.domain.Order
import br.com.vinisantosdev.satsflow.enuns.OrderStatus
import br.com.vinisantosdev.satsflow.enuns.OrderType
import br.com.vinisantosdev.satsflow.enuns.PaymentMethod
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class OrderResponse(
    val id: UUID,
    val type: OrderType,
    val amountBtc: BigDecimal,
    val pricePerBtc: BigDecimal,
    val status: OrderStatus,
    val createdAt: Instant,
    val paymentMethod: PaymentMethod,
    val totalBrl: BigDecimal,
    val expiresAt: Instant?,
    val quotedAt: Instant,
    val quoteSource: String = "MOCK",
    val simulated: Boolean = true,
    val premiumPercent: BigDecimal = BigDecimal.ZERO,
    val minBrl: BigDecimal = totalBrl,
    val maxBrl: BigDecimal = totalBrl,
)

fun Order.toResponse(): OrderResponse = OrderResponse(
    id = this.id,
    type = this.type,
    amountBtc = this.amountBtc,
    pricePerBtc = this.pricePerBtc,
    status = this.status,
    createdAt = this.createdAt,
    quotedAt = createdAt,
    paymentMethod = paymentMethod,
    totalBrl = totalBrl,
    expiresAt = expiresAt,
)
