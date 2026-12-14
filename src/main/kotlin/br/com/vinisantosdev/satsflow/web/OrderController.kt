package br.com.vinisantosdev.satsflow.web

import br.com.vinisantosdev.satsflow.dto.CreateOrderRequest
import br.com.vinisantosdev.satsflow.dto.OrderResponse
import br.com.vinisantosdev.satsflow.cache.OrderCacheService
import br.com.vinisantosdev.satsflow.usecase.OrderUseCase
import com.nimbusds.jose.jwk.source.RateLimitReachedException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.*
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.UUID
import java.time.Duration
import br.com.vinisantosdev.satsflow.dto.BookFilter
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("/api/v1/orders")
class OrderController(
    private val orderUseCase: OrderUseCase,
    private val cacheService: OrderCacheService,
) {

    // POST /api/v1/orders — cria uma nova ordem
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun createOrder(
        @Validated @RequestBody request: CreateOrderRequest,
        @AuthenticationPrincipal jwt: Jwt,
    ): Mono<OrderResponse> {
        val userId = UUID.fromString(jwt.subject)

        val amount = request.amountBrl
        if (amount.signum() <= 0 || amount.scale() !in 0..2 || amount.precision() - amount.scale() > 16)
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Valor inválido")
        return cacheService.checkRateLimit(userId.toString())
            .flatMap { allowed ->
                if (!allowed)
                    Mono.error(RateLimitReachedException())
                else
                    orderUseCase.createOrder(userId, request)
            }
    }

    // GET /api/v1/orders — lista ordens abertas
    @GetMapping
    fun listOpenOrders(@ModelAttribute filter: BookFilter): Flux<OrderResponse> = orderUseCase.listOpenOrders(filter)

    // GET /api/v1/orders/mine — ordens do usuário autenticado
    @GetMapping("/mine")
    fun myOrders(@AuthenticationPrincipal jwt: Jwt): Flux<OrderResponse> {
        val userId = UUID.fromString(jwt.subject)
        return orderUseCase.getUserOrders(userId)
    }

    // DELETE /api/v1/orders/{id} — cancela uma ordem
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancelOrder(
        @PathVariable id: UUID,
        @AuthenticationPrincipal jwt: Jwt,
    ): Mono<Void> {
        val userId = UUID.fromString(jwt.subject)
        return orderUseCase.cancelOrder(id, userId)
    }

    @GetMapping("/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun orderStream(@ModelAttribute filter: BookFilter): Flux<ServerSentEvent<List<OrderResponse>>> =
        orderUseCase.listOpenOrders(filter).collectList()
            .repeatWhen { it.delayElements(Duration.ofSeconds(5)) }
            .map { ServerSentEvent.builder(it).event("snapshot").build() }
}
