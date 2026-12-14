package br.com.vinisantosdev.satsflow.plans

import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
class PlanController(private val service: PlanService) {
    @GetMapping("/api/v1/plans")
    fun catalog() = service.catalog

    @GetMapping("/api/v1/plans/me")
    fun dashboard(@AuthenticationPrincipal jwt: Jwt) = service.dashboard(UUID.fromString(jwt.subject))
}
