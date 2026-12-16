package snippetsearcher.snippets.snippet

import com.jayway.jsonpath.JsonPath
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.asset.FakeAssetClient
import snippetsearcher.snippets.asset.FakeAssetConfiguration
import snippetsearcher.snippets.jobs.JobKind
import snippetsearcher.snippets.jobs.JobStatus
import snippetsearcher.snippets.jobs.SnippetJob
import snippetsearcher.snippets.jobs.SnippetJobId
import snippetsearcher.snippets.jobs.SnippetJobRepository
import snippetsearcher.snippets.language.ValidationError
import snippetsearcher.snippets.language.ValidationResult
import snippetsearcher.snippets.permissions.FakePermissionsClient
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

@Import(
    TestcontainersConfiguration::class,
    FakePrintScriptConfiguration::class,
    FakeAssetConfiguration::class,
    FakePermissionsConfiguration::class,
)
@SpringBootTest
@AutoConfigureMockMvc
class SnippetLintTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val printScript: FakePrintScriptClient,
    @Autowired private val repository: SnippetRepository,
    @Autowired private val jobs: SnippetJobRepository,
    @Autowired private val asset: FakeAssetClient,
    @Autowired private val permissions: FakePermissionsClient,
) {
    // Un dueño por test: las reglas y los snippets de otros tests siguen en la base
    private val ana = "auth0|lint-${UUID.randomUUID()}"

    private val body =
        """
        {"name":"Saludo","description":"Pide un nombre","language":"printscript","version":"1.1","content":"println(1);"}
        """.trimIndent()

    private val updateBody =
        """
        {"name":"Saludo","description":"Pide un nombre","language":"printscript","version":"1.0","content":"println(2);"}
        """.trimIndent()

    @BeforeEach
    fun limpiarFakes() {
        printScript.clear()
        asset.clear()
        permissions.clear()
    }

    @Test
    fun `crear deja el snippet pending y encola el linteo`() {
        val id =
            create()
                .andExpect {
                    status { isCreated() }
                    jsonPath("$.compliance") { value("pending") }
                }.id()

        assertEquals(LintStatus.PENDING, statusOf(id))
        assertEquals(JobStatus.QUEUED, lintJobOf(id)?.status)
    }

    @Test
    fun `actualizar un snippet ya linteado lo deja pending y encola el linteo`() {
        val id = create().id()
        markLinted(id)

        update(id).andExpect {
            status { isOk() }
            jsonPath("$.compliance") { value("pending") }
        }

        assertEquals(LintStatus.PENDING, statusOf(id))
        assertEquals(JobStatus.QUEUED, lintJobOf(id)?.status)
    }

    @Test
    fun `no se encola el linteo si la creacion se rechazo o fallo`() {
        val jobsBefore = jobs.count()

        printScript.result = ValidationResult.Checked(listOf(ValidationError("Falta el punto y coma", 1, 11)))
        create().andExpect { status { isBadRequest() } }

        printScript.result = ValidationResult.Checked(emptyList())
        asset.failWith = "connection refused"
        create().andExpect { status { isBadGateway() } }

        assertEquals(jobsBefore, jobs.count())
    }

    @Test
    fun `no se encola el linteo si la actualizacion se rechazo o fallo`() {
        val id = create().id()
        markLinted(id)

        printScript.result = ValidationResult.Checked(listOf(ValidationError("Falta el punto y coma", 1, 11)))
        update(id).andExpect { status { isBadRequest() } }

        printScript.result = ValidationResult.Checked(emptyList())
        asset.failWith = "connection refused"
        update(id).andExpect { status { isBadGateway() } }

        assertEquals(JobStatus.FINISHED, lintJobOf(id)?.status)
        assertEquals(LintStatus.COMPLIANT, statusOf(id))
    }

    @Test
    fun `el detalle y el listado traen el estado de linteo`() {
        val id = create().id()
        repository.updateLintStatus(id, LintStatus.NOT_COMPLIANT)

        mockMvc
            .get("/snippets/{id}", id) {
                with(jwt().jwt { it.subject(ana) }.authorities(readSnippets))
            }.andExpect { jsonPath("$.compliance") { value("not-compliant") } }

        mockMvc
            .get("/snippets") {
                with(jwt().jwt { it.subject(ana) }.authorities(readSnippets))
            }.andExpect { jsonPath("$.snippets[0].compliance") { value("not-compliant") } }
    }

    @Test
    fun `el listado con un estado de linteo inventado responde 400 con los valores aceptados`() {
        mockMvc
            .get("/snippets?compliance=casi") {
                with(jwt().jwt { it.subject(ana) }.authorities(readSnippets))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.detail") { value(containsString("pending, compliant, not-compliant, failed")) }
            }
    }

    private fun create() =
        mockMvc.post("/snippets") {
            with(jwt().jwt { it.subject(ana) }.authorities(writeSnippets))
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun update(id: UUID) =
        mockMvc.put("/snippets/{id}", id) {
            with(jwt().jwt { it.subject(ana) }.authorities(writeSnippets))
            contentType = MediaType.APPLICATION_JSON
            content = updateBody
        }

    private fun ResultActionsDsl.id(): UUID =
        UUID.fromString(JsonPath.read(andReturn().response.contentAsString, "$.id"))

    private fun markLinted(id: UUID) {
        repository.updateLintStatus(id, LintStatus.COMPLIANT)
        jobs.save(SnippetJob(SnippetJobId(id, JobKind.LINT), JobStatus.FINISHED, 1, null, Instant.now()))
    }

    private fun statusOf(id: UUID) = repository.findById(id).orElseThrow().lintStatus

    private fun lintJobOf(id: UUID) = jobs.findById(SnippetJobId(id, JobKind.LINT)).orElse(null)

    private companion object {
        val writeSnippets = SimpleGrantedAuthority("SCOPE_write:snippets")
        val readSnippets = SimpleGrantedAuthority("SCOPE_read:snippets")
    }
}
