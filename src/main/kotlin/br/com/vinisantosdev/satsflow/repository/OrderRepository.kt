package br.com.vinisantosdev.satsflow.repository

import br.com.vinisantosdev.satsflow.domain.Order
import br.com.vinisantosdev.satsflow.domain.Trade
import br.com.vinisantosdev.satsflow.domain.User
import br.com.vinisantosdev.satsflow.enuns.OrderStatus
import br.com.vinisantosdev.satsflow.enuns.TradeStatus
import org.springframework.data.r2dbc.repository.Query
import org.springframework.data.repository.reactive.ReactiveCrudRepository
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.math.BigDecimal
import java.util.UUID

interface OrderRepository : ReactiveCrudRepository<Order, UUID> {

    @Query("""
        SELECT * FROM orders
        WHERE status = 'OPEN' AND user_id IS NOT NULL AND expires_at > CURRENT_TIMESTAMP
          AND (CAST(:side AS VARCHAR) IS NULL OR type = :side)
          AND (CAST(:method AS VARCHAR) IS NULL OR payment_method = :method)
          AND (CAST(:minimum AS NUMERIC) IS NULL OR total_brl >= :minimum)
          AND (CAST(:maximum AS NUMERIC) IS NULL OR total_brl <= :maximum)
        ORDER BY created_at DESC, id DESC LIMIT :count OFFSET :skip
    """)
    fun openPage(side: String?, method: String?, minimum: BigDecimal?, maximum: BigDecimal?,
                 count: Int, skip: Int): Flux<Order>

    @Query("SELECT * FROM orders WHERE id = :id AND user_id IS NOT NULL FOR UPDATE")
    fun lockOrder(id: UUID): Mono<Order>

    fun findByUserIdAndStatus(userId: UUID, status: OrderStatus): Flux<Order>

    // Busca ordens de venda compatíveis com uma ordem de compra
    // (tipo SELL, abertas, preço <= o que o comprador quer pagar)
    @Query("""
        SELECT * FROM orders
        WHERE type = 'SELL'
          AND status = 'OPEN' AND expires_at > CURRENT_TIMESTAMP
          AND price_per_btc <= :maxPrice
          AND amount_btc = :minAmount AND payment_method = :method AND total_brl = :total AND user_id <> :owner
        ORDER BY price_per_btc ASC, created_at ASC
        LIMIT :limit FOR UPDATE SKIP LOCKED
    """)
    fun findMatchingSellOrders(
        maxPrice: BigDecimal,
        minAmount: BigDecimal,
        method: String, total: BigDecimal, owner: UUID,
        limit: Int = 10,
    ): Flux<Order>

    // Busca ordens de compra compatíveis com uma ordem de venda
    @Query("""
        SELECT * FROM orders
        WHERE type = 'BUY'
          AND status = 'OPEN' AND expires_at > CURRENT_TIMESTAMP
          AND price_per_btc >= :minPrice
          AND amount_btc = :minAmount AND payment_method = :method AND total_brl = :total AND user_id <> :owner
        ORDER BY price_per_btc DESC, created_at ASC
        LIMIT :limit FOR UPDATE SKIP LOCKED
    """)
    fun findMatchingBuyOrders(
        minPrice: BigDecimal,
        minAmount: BigDecimal,
        method: String, total: BigDecimal, owner: UUID,
        limit: Int = 10,
    ): Flux<Order>
}
