package snippetsearcher.snippets.formatting

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.asset.ContentResult
import snippetsearcher.snippets.asset.FakeAssetClient
import snippetsearcher.snippets.asset.FakeAssetConfiguration
import snippetsearcher.snippets.jobs.JobKind
import snippetsearcher.snippets.jobs.JobLedger
import snippetsearcher.snippets.jobs.JobStatus
import snippetsearcher.snippets.jobs.SnippetJobId
import snippetsearcher.snippets.jobs.SnippetJobRepository
import snippetsearcher.snippets.language.FormatResult
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import snippetsearcher.snippets.snippet.CreateSnippetResult
import snippetsearcher.snippets.snippet.FindSnippetResult
import snippetsearcher.snippets.snippet.NewSnippet
import snippetsearcher.snippets.snippet.SnippetService
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Formatear un snippet en segundo plano (US 12), y lo que eso cambia al leerlo.
 *
 * Lo que de verdad se prueba acá es la decisión del ticket: **el original no se pierde y lo que se lee
 * es el formateado**. Sin la segunda mitad, el trabajo guardaría una copia que nadie lee y la US no
 * tendría efecto; sin la primera, la descarga original de la US 13 no tendría qué devolver.
 *
 * Streams propios, los cuatro: cada contexto de Spring registra sus consumidores en el grupo, y en un
 * grupo de Redis cada mensaje le llega a uno solo.
 */
@Import(
    TestcontainersConfiguration::class,
    FakePrintScriptConfiguration::class,
    FakeAssetConfiguration::class,
    FakePermissionsConfiguration::class,
)
@SpringBootTest
@TestPropertySource(
    properties = [
        "snippets.format-runs.stream=snippets.format-runs.formatjob",
        "snippets.format-runs.group=snippets-formatjob",
        "snippets.lint-runs.stream=snippets.lint-runs.formatjob",
        "snippets.lint-runs.group=snippets-formatjob",
        "snippets.test-runs.stream=snippets.test-runs.formatjob",
        "snippets.test-runs.group=snippets-formatjob",
        "snippets.rule-changes.stream=snippets.rule-changes.formatjob",
        "snippets.rule-changes.group=snippets-formatjob",
    ],
)
class FormatJobTest(
    @Autowired private val snippets: SnippetService,
    @Autowired private val job: FormatJob,
    @Autowired private val ledger: JobLedger,
    @Autowired private val jobs: SnippetJobRepository,
    @Autowired private val printScript: FakePrintScriptClient,
    @Autowired private val asset: FakeAssetClient,
) {
    private val dueno = "auth0|ana-${UUID.randomUUID()}"

    @BeforeEach
    fun cargarElFake() {
        printScript.formatResult = FormatResult.Formatted(FORMATEADO)
    }

    @Test
    fun `el trabajo guarda el formateado aparte y el original queda intacto`() {
        val id = guardarSnippet()

        ledger.enqueue(id, JobKind.FORMAT)
        job.run(id)

        assertEquals(JobStatus.FINISHED, trabajo(id)?.status)
        assertEquals(FORMATEADO, asset.formatted(id), "no quedó la versión formateada")
        // Lo que pide la US 13: el original se sigue pudiendo recuperar
        assertEquals(ORIGINAL, assertIs<ContentResult.Found>(asset.get(id)).content)
    }

    @Test
    fun `leer el snippet devuelve el formateado, no el original`() {
        val id = guardarSnippet()
        ledger.enqueue(id, JobKind.FORMAT)
        job.run(id)

        val leido = snippets.find(dueno, id)

        // Es lo que hace visible la US 12: el usuario ve sus snippets formateados
        assertEquals(FORMATEADO, assertIs<FindSnippetResult.Found>(leido).content)
    }

    @Test
    fun `antes de que el trabajo corra se lee el original`() {
        val id = guardarSnippet()

        val leido = snippets.find(dueno, id)

        assertEquals(ORIGINAL, assertIs<FindSnippetResult.Found>(leido).content)
    }

    @Test
    fun `guardar el snippet descarta el formateado viejo`() {
        val id = guardarSnippet()
        ledger.enqueue(id, JobKind.FORMAT)
        job.run(id)
        assertEquals(FORMATEADO, asset.formatted(id))

        snippets.update(dueno, id, NewSnippet("Saludo", "Imprime 2", "printscript", "1.1", OTRO_ORIGINAL))

        // Si quedara el formateado viejo, el usuario veria desaparecer lo que acaba de escribir
        assertNull(asset.formatted(id), "quedó la versión formateada del contenido viejo")
        assertEquals(OTRO_ORIGINAL, assertIs<FindSnippetResult.Found>(snippets.find(dueno, id)).content)
        // Y queda encolado de nuevo, para rehacerla
        esperar { trabajo(id) != null }
    }

    @Test
    fun `un codigo que el lenguaje no puede formatear no se reintenta`() {
        val id = guardarSnippet()
        printScript.formatResult = FormatResult.Rejected("falta un ';'")

        ledger.enqueue(id, JobKind.FORMAT)
        job.run(id)

        // Es un resultado, no una falla: reintentarlo daria lo mismo para siempre
        assertEquals(JobStatus.FINISHED, trabajo(id)?.status)
        assertNull(asset.formatted(id))
        // Y sin copia formateada se sigue leyendo el original, que es lo que el usuario escribio
        assertEquals(ORIGINAL, assertIs<FindSnippetResult.Found>(snippets.find(dueno, id)).content)
    }

    @Test
    fun `si PrintScript no contesta el trabajo queda para reintentar`() {
        val id = guardarSnippet()
        printScript.formatResult = FormatResult.Failed("PrintScript no respondió")

        ledger.enqueue(id, JobKind.FORMAT)
        job.run(id)

        val trabajo = trabajo(id)
        assertEquals(JobStatus.QUEUED, trabajo?.status, "sin resultado hay que volver a intentarlo")
        assertEquals(1, trabajo?.attempts)
    }

    @Test
    fun `borrar el snippet se lleva las dos versiones`() {
        val id = guardarSnippet()
        ledger.enqueue(id, JobKind.FORMAT)
        job.run(id)

        snippets.delete(dueno, id)

        assertNull(asset.formatted(id), "quedó la versión formateada de un snippet borrado")
    }

    private fun guardarSnippet(): UUID {
        val creado = snippets.create(dueno, NewSnippet("Saludo", "Imprime 1", "printscript", "1.1", ORIGINAL))
        return assertIs<CreateSnippetResult.Created>(creado).snippet.id
    }

    private fun trabajo(snippetId: UUID) = jobs.findById(SnippetJobId(snippetId, JobKind.FORMAT)).orElse(null)

    private fun esperar(condicion: () -> Boolean) {
        val limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(ESPERA_SEGUNDOS)
        while (System.nanoTime() < limite) {
            if (condicion()) return
            Thread.sleep(50)
        }
        assertTrue(condicion(), "la condición no se cumplió en $ESPERA_SEGUNDOS s")
    }

    private companion object {
        const val ESPERA_SEGUNDOS = 30L
        const val ORIGINAL = "println( 1 );"
        const val OTRO_ORIGINAL = "println( 2 );"
        const val FORMATEADO = "println(1);"
    }
}
