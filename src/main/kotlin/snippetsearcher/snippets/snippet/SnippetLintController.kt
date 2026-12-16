package snippetsearcher.snippets.snippet

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import snippetsearcher.snippets.language.LintViolation
import java.util.UUID

@RestController
@RequestMapping("/snippets")
class SnippetLintController(
    private val access: SnippetAccess,
) {
    @GetMapping("/{id}/lint")
    fun lint(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable id: UUID,
    ): ResponseEntity<out Any> {
        val userId = jwt.subject ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        return when (val read = access.readable(userId, id)) {
            is ReadAccess.Granted -> ResponseEntity.ok(read.snippet.toLintResponse())

            ReadAccess.Denied -> ResponseEntity.notFound().build()

            is ReadAccess.Unknown ->
                ResponseEntity
                    .status(HttpStatus.BAD_GATEWAY)
                    .body(UpstreamErrorResponse("No se pudo verificar el acceso al snippet"))
        }
    }
}

private fun Snippet.toLintResponse() =
    LintViolationsResponse(
        lintStatus.value,
        if (lintStatus == LintStatus.NOT_COMPLIANT) lintViolations else emptyList(),
    )

data class LintViolationsResponse(
    val compliance: String,
    val violations: List<LintViolation>,
)
