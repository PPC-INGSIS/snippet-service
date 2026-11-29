package snippetsearcher.snippets.snippet

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Lo que el usuario escribió, sin formatear: la descarga "original" de la US 13.
 *
 * Un controller aparte, como el de formatear: `SnippetController` es el CRUD del snippet, y esto es leer
 * una de sus versiones. Los errores son los mismos que los del `GET` y salen de [toResponse].
 *
 * Una ruta y no `?version=original` porque `version` ya es la del lenguaje (1.0, 1.1).
 */
@RestController
@RequestMapping("/snippets")
class SnippetOriginalController(
    private val service: SnippetService,
) {
    // Solo el contenido: los datos del snippet ya los tiene quien lo está viendo
    @GetMapping("/{id}/original")
    fun original(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ): ResponseEntity<out Any> {
        val userId = jwt.subject ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        return service.findOriginal(userId, id).toResponse { ResponseEntity.ok(SnippetContentResponse(it.content)) }
    }
}

data class SnippetContentResponse(
    val content: String,
)
