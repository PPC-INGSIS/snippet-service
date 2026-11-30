package snippetsearcher.snippets.snippet

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import snippetsearcher.snippets.language.LintResult
import snippetsearcher.snippets.language.LintViolation
import java.util.UUID

/**
 * Qué reglas de linteo no cumple un snippet (US 6). Lintea lo que ve el usuario, sin guardar nada:
 * el estado de linteo lo siguen dejando crear, actualizar y los trabajos en segundo plano.
 *
 * El acceso y los errores de lectura son los del `GET` y salen de [toResponse]. Los del linteo, con el
 * mismo criterio que formatear.
 */
@RestController
@RequestMapping("/snippets")
class SnippetLintController(
    private val service: SnippetService,
    private val linter: SnippetLinter,
) {
    @GetMapping("/{id}/lint")
    fun lint(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ): ResponseEntity<out Any> {
        val userId = jwt.subject ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        return service.find(userId, id).toResponse { found ->
            when (val result = linter.violations(found.snippet, found.content)) {
                is LintResult.Linted -> ResponseEntity.ok(LintViolationsResponse(result.violations))

                // 500: el lenguaje sale de nuestros datos, no del pedido (ya quedó en el log)
                null -> ResponseEntity.internalServerError().build()

                is LintResult.Rejected ->
                    ResponseEntity.badRequest().body(
                        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, result.message),
                    )

                is LintResult.Failed ->
                    ResponseEntity
                        .status(HttpStatus.BAD_GATEWAY)
                        .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "No se pudo lintear el snippet"))
            }
        }
    }
}

data class LintViolationsResponse(
    val violations: List<LintViolation>,
)
