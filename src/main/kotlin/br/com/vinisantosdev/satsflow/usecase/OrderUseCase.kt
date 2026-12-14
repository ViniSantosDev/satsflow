package br.com.vinisantosdev.satsflow.usecase

import br.com.vinisantosdev.satsflow.dto.BookFilter
import br.com.vinisantosdev.satsflow.plans.PlanService
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate
import br.com.vinisantosdev.satsflow.dto.CreateOrderRequest
import br.com.vinisantosdev.satsflow.domain.Order
import br.com.vinisantosdev.satsflow.dto.OrderResponse
import br.com.vinisantosdev.satsflow.domain.Trade
import br.com.vinisantosdev.satsflow.dto.toDomain
import br.com.vinisantosdev.satsflow.dto.toResponse
import br.com.vinisantosdev.satsflow.enuns.OrderStatus
import br.com.vinisantosdev.satsflow.enuns.OrderType
import br.com.vinisantosdev.satsflow.repository.OrderRepository
import br.com.vinisantosdev.satsflow.strategy.OrderMatchingContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.*

@Service
class OrderUseCase(
    private val orderRepository: OrderRepository,
    private val plans: PlanService,
    private val template: R2dbcEntityTemplate,
    private val matchingContext: OrderMatchingContext,
    private val validationChain: OrderValidationChain,
    private val eventPublisher: OrderEventPublisher,
    private val priceQuoteService: PriceQuoteService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun createOrder(userId: UUID, request: CreateOrderRequest): Mono<OrderResponse> {
        return priceQuoteService.getCurrentBtcPrice()
            .map { price -> request.toDomain(userId, price) }
            .flatMap { order -> validationChain.build().validate(order) }
            .flatMap { validOrder -> plans.checkCapacity(userId).then(template.insert(validOrder)) }
            .flatMap { savedOrder ->
                eventPublisher.publishOrderCreated(savedOrder)
                    .thenReturn(savedOrder)
            }
            .flatMap { savedOrder ->
                tryMatch(savedOrder).then(orderRepository.findById(savedOrder.id))
            }
            .map { it.toResponse() }
            .doOnSuccess { log.info("Ordem criada") }
    }

    fun listOpenOrders(filter: BookFilter): Flux<OrderResponse> {
        filter.validate()
        return orderRepository.openPage(
            filter.type?.name, filter.paymentMethod?.name, filter.minBrl, filter.maxBrl,
            filter.size, filter.page * filter.size
        ).map { it.toResponse() }
    }

    fun getUserOrders(userId: UUID): Flux<OrderResponse> =
        orderRepository.findByUserIdAndStatus(userId, OrderStatus.OPEN)
            .filter { it.expiresAt?.isAfter(java.time.Instant.now()) == true }
            .map { it.toResponse() }

    @Transactional
    fun cancelOrder(orderId: UUID, userId: UUID): Mono<Void> =
        orderRepository.lockOrder(orderId)
            .filter { it.userId == userId }
            .switchIfEmpty(Mono.error(IllegalArgumentException("Ordem não encontrada ou sem permissão")))
            .filter { it.status == OrderStatus.OPEN }
            .switchIfEmpty(Mono.error(IllegalStateException("Apenas ordens abertas podem ser canceladas")))
            .map { it.copy(status = OrderStatus.CANCELLED) }
            .flatMap { orderRepository.save(it) }
            .then()

    private fun tryMatch(order: Order): Mono<Void> =
        matchingContext.findMatches(order)
            .next()
            .flatMap { matchedOrder ->
                val (buyOrder, sellOrder) = if (order.type == OrderType.BUY)
                    order to matchedOrder
                else
                    matchedOrder to order

                val trade = Trade(
                    buyOrderId = buyOrder.id,
                    sellOrderId = sellOrder.id,
                    buyerId = buyOrder.userId,
                    sellerId = sellOrder.userId,
                    amountBtc = minOf(buyOrder.amountBtc, sellOrder.amountBtc),
                    pricePerBtc = sellOrder.pricePerBtc,
                    totalBrl = sellOrder.totalBrl,
                )

                template.insert(trade)
                    .flatMap { savedTrade ->
                        val updateBuy = orderRepository.save(buyOrder.copy(status = OrderStatus.MATCHED))
                        val updateSell = orderRepository.save(sellOrder.copy(status = OrderStatus.MATCHED))

                        updateBuy.then(updateSell)
                            .flatMap {
                                eventPublisher.publishOrderMatched(savedTrade)
                            }
                            .doOnSuccess {
                                log.info("Match realizado")
                            }
                    }
            }
            .then()
}
