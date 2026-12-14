package br.com.vinisantosdev.satsflow.plans

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class Tier(val monthlyBrl: BigDecimal, val maxOpenOrders: Int) {
    FREE(BigDecimal("0.00"), 3),
    PRO(BigDecimal("29.90"), 30),
    BUSINESS(BigDecimal("99.90"), 100)
}

data class Plan(val tier: Tier, val monthlyBrl: BigDecimal, val maxOpenOrders: Int)
data class Catalog(
    val limitsEnabled: Boolean,
    val plans: List<Plan> = Tier.entries.map { Plan(it, it.monthlyBrl, it.maxOpenOrders) },
    val tradingFeePercent: Int = 0,
    val billingEnabled: Boolean = false
)

data class Usage(val tier: Tier, val expiresAt: Instant?, val openOrders: Long, val limitsEnabled: Boolean) {
    val maxOpenOrders = tier.maxOpenOrders
    val availableSlots = if (limitsEnabled) (maxOpenOrders - openOrders).coerceAtLeast(0L) else null
}

data class Activity(val completedTrades: Long, val completedVolumeBrl: BigDecimal)
data class Dashboard(val usage: Usage, val activity: Activity)

@Service
class PlanService(
    private val db: DatabaseClient,
    @Value("\${app.plans.limits-enabled:false}") private val enabled: Boolean
) {
    val catalog = Catalog(enabled)

    private fun usage(id: UUID) = db.sql("""
        SELECT COALESCE(g.tier, 'FREE') AS tier, g.expires_at,
            (SELECT COUNT(*) FROM orders o WHERE o.user_id=u.id
             AND o.status='OPEN' AND o.expires_at > statement_timestamp()) AS used
        FROM users u LEFT JOIN plan_grants g ON g.user_id=u.id AND g.expires_at > statement_timestamp()
        WHERE u.id=:id AND u.is_active IS TRUE
    """).bind("id", id).map { row, _ ->
        Usage(Tier.valueOf(row.get("tier", String::class.java)!!),
            row.get("expires_at", Instant::class.java), row.get("used", Long::class.javaObjectType)!!, enabled)
    }.one().switchIfEmpty(Mono.error(ResponseStatusException(HttpStatus.FORBIDDEN)))

    fun dashboard(id: UUID) = usage(id).flatMap { usage ->
        db.sql("""
            SELECT COUNT(*) AS completed, COALESCE(SUM(total_brl), 0) AS volume
            FROM trades WHERE status='COMPLETED' AND (buyer_id=:id OR seller_id=:id)
        """).bind("id", id).map { row, _ ->
            Dashboard(usage, Activity(row.get("completed", Long::class.javaObjectType)!!,
                row.get("volume", BigDecimal::class.java)!!))
        }.one()
    }

    // A segunda consulta enxerga o commit do criador anterior em READ COMMITTED.
    @Transactional(propagation = Propagation.MANDATORY)
    fun checkCapacity(id: UUID): Mono<Void> {
        if (!enabled) return Mono.empty()
        return db.sql("SELECT id FROM users WHERE id=:id AND is_active IS TRUE FOR NO KEY UPDATE")
            .bind("id", id).fetch().one()
            .switchIfEmpty(Mono.error(ResponseStatusException(HttpStatus.FORBIDDEN)))
            .then(usage(id)).flatMap { current ->
                if (current.availableSlots == 0L) Mono.error<Void>(ResponseStatusException(HttpStatus.CONFLICT))
                else Mono.empty<Void>()
            }
    }
}
