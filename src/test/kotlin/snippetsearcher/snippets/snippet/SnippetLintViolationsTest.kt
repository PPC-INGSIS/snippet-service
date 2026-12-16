package snippetsearcher.snippets.snippet

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.asset.FakeAssetConfiguration
import snippetsearcher.snippets.language.LintViolation
import snippetsearcher.snippets.permissions.FakePermissionsClient
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import java.util.UUID
import kotlin.test.assertEquals

// Qué reglas de linteo no cumple un snippet (US 6).
// Misma configuración que SnippetOriginalTest: Spring reutiliza el contexto y no levanta otro
@Import(
    TestcontainersConfiguration::class,
    FakePrintScriptConfiguration::class,
    FakeAssetConfiguration::class,
    FakePermissionsConfiguration::class,
)
@SpringBootTest
@AutoConfigureMockMvc
class SnippetLintViolationsTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val repository: SnippetRepository,
    @Autowired private val printScript: FakePrintScriptClient,
    @Autowired private val permissions: FakePermissionsClient,
) {
    private val violation = LintViolation("println-argument", "println solo acepta un identificador o un literal", 2, 9)

    @BeforeEach
    fun limpiar() {
        permissions.clear()
    }

    @Test
    fun `GET lint de un snippet not-compliant devuelve las violaciones guardadas`() {
        val sinPosicion = LintViolation("sin-posicion", "Algo", null, null)
        val id = guardado("auth0|ana", LintStatus.NOT_COMPLIANT, listOf(violation, sinPosicion))

        lint(id, "auth0|ana").andExpect {
            status { isOk() }
            jsonPath("$.compliance") { value("not-compliant") }
            jsonPath("$.violations.length()") { value(2) }
            jsonPath("$.violations[0].rule") { value("println-argument") }
            jsonPath("$.violations[0].message") { value(violation.message) }
            jsonPath("$.violations[0].line") { value(2) }
            jsonPath("$.violations[0].column") { value(9) }
            jsonPath("$.violations[1].line") { value(null) }
            jsonPath("$.violations[1].column") { value(null) }
        }
    }

    @Test
    fun `GET lint de un snippet compliant devuelve la lista vacia`() {
        val id = guardado("auth0|ana", LintStatus.COMPLIANT)

        lint(id, "auth0|ana").andExpect {
            status { isOk() }
            jsonPath("$.compliance") { value("compliant") }
            jsonPath("$.violations") { isEmpty() }
        }
    }

    @Test
    fun `GET lint de un snippet pending devuelve la lista vacia aunque haya violaciones guardadas`() {
        val id = guardado("auth0|ana", LintStatus.PENDING, listOf(violation))

        lint(id, "auth0|ana").andExpect {
            status { isOk() }
            jsonPath("$.compliance") { value("pending") }
            jsonPath("$.violations") { isEmpty() }
        }
    }

    @Test
    fun `GET lint de un snippet failed devuelve la lista vacia aunque haya violaciones guardadas`() {
        val id = guardado("auth0|ana", LintStatus.FAILED, listOf(violation))

        lint(id, "auth0|ana").andExpect {
            status { isOk() }
            jsonPath("$.compliance") { value("failed") }
            jsonPath("$.violations") { isEmpty() }
        }
    }

    @Test
    fun `GET lint de un snippet compartido responde 200`() {
        val id = guardado("auth0|ana", LintStatus.NOT_COMPLIANT, listOf(violation))
        permissions.registerReader(id, "auth0|beto")

        lint(id, "auth0|beto").andExpect {
            status { isOk() }
            jsonPath("$.violations[0].rule") { value("println-argument") }
        }
    }

    // 404 y no 403, como en el GET: un 403 le confirmaría a cualquiera que ese id existe
    @Test
    fun `GET lint de un snippet de otro usuario responde 404`() {
        val id = guardado("auth0|ana", LintStatus.COMPLIANT)

        lint(id, "auth0|intruso").andExpect { status { isNotFound() } }
    }

    @Test
    fun `GET lint con Permisos caido responde 502`() {
        val id = guardado("auth0|ana", LintStatus.COMPLIANT)
        permissions.failWith = "connection refused"

        lint(id, "auth0|beto").andExpect {
            status { isBadGateway() }
            jsonPath("$.message") { value("No se pudo verificar el acceso al snippet") }
        }
    }

    @Test
    fun `GET lint no llama a PrintScript`() {
        val id = guardado("auth0|ana", LintStatus.NOT_COMPLIANT, listOf(violation))
        val lintCalls = printScript.lintCalls

        lint(id, "auth0|ana").andExpect { status { isOk() } }

        assertEquals(lintCalls, printScript.lintCalls)
    }

    private fun guardado(
        ownerId: String,
        status: LintStatus,
        violations: List<LintViolation> = emptyList(),
    ): UUID {
        val id = UUID.randomUUID()
        val snippet = Snippet(id, ownerId, "Saludo", "Pide un nombre", "printscript", "1.1")
        snippet.lintStatus = status
        snippet.lintViolations = violations
        repository.save(snippet)
        return id
    }

    private fun lint(
        id: UUID,
        sub: String,
    ) = mockMvc.get("/snippets/$id/lint") { with(jwt().jwt { it.subject(sub) }.authorities(READ)) }

    private companion object {
        val READ = SimpleGrantedAuthority("SCOPE_read:snippets")
    }
}
