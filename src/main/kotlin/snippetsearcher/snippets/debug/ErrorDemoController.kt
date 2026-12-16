package snippetsearcher.snippets.debug

import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

// Endpoint de prueba para ver un 500 en New Relic: la excepción no la atrapa nadie, así que Spring
// responde 500 y el agente la registra con su stack trace. Temporal, solo para dev
@RestController
class ErrorDemoController {
    private val log = LoggerFactory.getLogger(javaClass)

    @GetMapping("/debug/error")
    fun fallar(): Nothing {
        log.error("Error de prueba para New Relic")
        error("Error de prueba para New Relic")
        throw RuntimeException("Error de prueba para New Relic")
    }
}
