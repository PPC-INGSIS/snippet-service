package snippetsearcher.snippets.debug

import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException


@RestController
class BadGatewayDemoController {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client = RestClient.create()

    @GetMapping("/debug/bad-gateway")
    fun badGateway(): ResponseEntity<Map<String, String>> =
        try {
            client.get().uri(SERVICIO_INEXISTENTE).retrieve().toBodilessEntity()
            ResponseEntity.ok(mapOf("estado" to "respondió"))
        } catch (e: RestClientException) {
            log.warn("El servicio de prueba no respondió: {}", e.message)
            ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(mapOf("error" to "No respondió el servicio de prueba"))
        }

    private companion object {
        const val SERVICIO_INEXISTENTE = "http://river-no-existe.invalid/"
    }
}