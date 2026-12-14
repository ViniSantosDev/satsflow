package br.com.vinisantosdev.satsflow.cache

import org.springframework.stereotype.Service
import reactor.core.publisher.Mono
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@Service
class OrderCacheService {

    private val rateLimitMap = ConcurrentHashMap<String, MutableList<Instant>>()

    // Rate limit simples em memória — ex: máx 5 ordens por usuário a cada 10s
    fun checkRateLimit(userId: String): Mono<Boolean> = Mono.fromCallable {
        val now = Instant.now()
        val windowStart = now.minusSeconds(10)

        val timestamps = rateLimitMap.computeIfAbsent(userId) { mutableListOf() }
        synchronized(timestamps) {
            timestamps.removeIf { it.isBefore(windowStart) }
            if (timestamps.size >= 5) {
                false
            } else {
                timestamps.add(now)
                true
            }
        }
    }
}
