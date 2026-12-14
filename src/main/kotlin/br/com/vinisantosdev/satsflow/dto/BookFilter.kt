package br.com.vinisantosdev.satsflow.dto

import br.com.vinisantosdev.satsflow.enuns.OrderType
import br.com.vinisantosdev.satsflow.enuns.PaymentMethod
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal

data class BookFilter(
    val type: OrderType? = null,
    val paymentMethod: PaymentMethod? = null,
    val minBrl: BigDecimal? = null,
    val maxBrl: BigDecimal? = null,
    val page: Int = 0,
    val size: Int = 20,
) {
    fun validate() {
        if (page !in 0..10000 || size !in 1..100 ||
            listOfNotNull(minBrl, maxBrl).any { it.signum() < 0 || it.scale() !in 0..2 || it.precision() - it.scale() > 16 } ||
            (minBrl != null && maxBrl != null && minBrl > maxBrl)
        ) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Filtros inválidos")
    }
}
