package snippetsearcher.snippets.formatting

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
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
import snippetsearcher.snippets.language.LintResult
import snippetsearcher.snippets.language.LintViolation
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import snippetsearcher.snippets.snippet.CreateSnippetResult
import snippetsearcher.snippets.snippet.FindSnippetResult
import snippetsearcher.snippets.snippet.LintStatus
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
 *
 * El ledger es un spy para poder hacer fallar el encolado del linteo. El resto de las llamadas son las reales.
 */
@MockitoSpyBean(types = [JobLedger::class])
@Import(
    TestcontainersConfiguration::class,
    FakePrintScriptConfiguration::class,
    FakeAssetConfiguration::class,
    FakePermissionsConfiguration::class,
)
@SpringBootTest
@TestPropertySource(
    properties = [
        // Esta clase prueba los trabajos de punta a punta: necesita los consumidores, que en los tests están apagados
        "snippets.jobs.consumers-enabled=true",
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
    @Autowired private val jobs: SnippetJobRepository,
    @Autowired private val printScript: FakePrintScriptClient,
    @Autowired private val asset: FakeAssetClient,
    @Autowired private val formatJob: FormatJob,
    @Autowired private val ledger: JobLedger,
) {
    private val dueno = "auth0|ana-${UUID.randomUUID()}"

    @BeforeEach
    fun cargarElFake() {
        // Antes de crear: crear ya encola el formateo, y el consumidor puede correrlo enseguida
        printScript.formatResult = FormatResult.Formatted(FORMATEADO)
    }

    @Test
    fun `crear un snippet lo formatea en segundo plano y el original queda intacto`() {
        val id = guardarSnippet()

        esperarElFormateo(id)

        assertEquals(JobStatus.FINISHED, trabajo(id)?.status)
        assertEquals(FORMATEADO, asset.formatted(id), "no quedó la versión formateada")
        // Lo que pide la US 13: el original se sigue pudiendo recuperar
        assertEquals(ORIGINAL, assertIs<ContentResult.Found>(asset.get(id)).content)
    }

    @Test
    fun `leer el snippet devuelve el formateado, no el original`() {
        val id = guardarSnippet()
        esperarElFormateo(id)

        val leido = snippets.find(dueno, id)

        // Es lo que hace visible la US 12: el usuario ve sus snippets formateados
        assertEquals(FORMATEADO, assertIs<FindSnippetResult.Found>(leido).content)
    }

    /*
     * Lo que se verifica es a dónde llega, no un estado intermedio: guardar encola el formateo y el
     * consumidor de verdad lo hace en otro hilo, así que mirar "la copia no existe" justo después del
     * update compite con él. Lo que tiene que pasar siempre es que la copia termine siendo la del
     * contenido nuevo.
     *
     * Si update descartara la copia después de encolar, un trabajo rápido escribiría la nueva y el
     * descarte la borraría: el trabajo terminaría y la copia no estaría. Este test lo agarra cuando el
     * consumidor le gana al descarte.
     */
    @Test
    fun `guardar el snippet rehace el formateado con el contenido nuevo`() {
        val id = guardarSnippet()
        esperarElFormateo(id)
        assertEquals(FORMATEADO, asset.formatted(id))
        printScript.formatResult = FormatResult.Formatted(OTRO_FORMATEADO)

        snippets.update(dueno, id, NewSnippet("Saludo", "Imprime 2", "printscript", "1.1", OTRO_ORIGINAL))

        esperar { trabajo(id)?.status == JobStatus.FINISHED }
        assertEquals(OTRO_FORMATEADO, asset.formatted(id), "la copia formateada no es la del contenido nuevo")
        assertEquals(OTRO_FORMATEADO, assertIs<FindSnippetResult.Found>(snippets.find(dueno, id)).content)
        // Y el original es lo que el usuario guardó: el formateo nunca lo pisa
        assertEquals(OTRO_ORIGINAL, assertIs<ContentResult.Found>(asset.get(id)).content)
    }

    /*
     * Cubre también lo que antes probaba "antes de que el trabajo corra se lee el original": sin copia
     * formateada, find devuelve el original. Ese test ya no se puede escribir sin competir con el
     * consumidor, porque crear encola el trabajo y puede terminar antes de que el test lea.
     */
    @Test
    fun `un codigo que el lenguaje no puede formatear no se reintenta`() {
        printScript.formatResult = FormatResult.Rejected("falta un ';'")

        val id = guardarSnippet()
        esperarElFormateo(id)

        // Es un resultado, no una falla: reintentarlo daria lo mismo para siempre
        val trabajo = trabajo(id)
        assertEquals(JobStatus.FINISHED, trabajo?.status)
        assertEquals(1, trabajo?.attempts)
        assertNull(asset.formatted(id))
        // Y sin copia formateada se sigue leyendo el original, que es lo que el usuario escribio
        assertEquals(ORIGINAL, assertIs<FindSnippetResult.Found>(snippets.find(dueno, id)).content)
    }

    @Test
    fun `si PrintScript no contesta el trabajo queda para reintentar`() {
        printScript.formatResult = FormatResult.Failed("PrintScript no respondió")

        val id = guardarSnippet()
        esperarElFormateo(id)

        val trabajo = trabajo(id)
        assertEquals(JobStatus.QUEUED, trabajo?.status, "sin resultado hay que volver a intentarlo")
        assertEquals(1, trabajo?.attempts)
    }

    // Como en el re-linteo: el primer formateo falla para tener el id antes de que el trabajo guarde la copia
    @Test
    fun `si no se puede encolar el linteo el formateo queda para reintentar`() {
        printScript.formatResult = FormatResult.Failed("PrintScript no respondió")
        val id = guardarSnippet()
        esperarElFormateo(id)
        esperarElLinteo(id)
        val linteoDeCrear = trabajoDeLinteo(id)?.updatedAt
        doThrow(DataAccessResourceFailureException("connection reset")).`when`(ledger).enqueue(id, JobKind.LINT)

        printScript.formatResult = FormatResult.Formatted(FORMATEADO)
        formatJob.run(id)

        assertEquals(JobStatus.QUEUED, trabajo(id)?.status, "sin el linteo asentado el formateo no está terminado")
        assertEquals(linteoDeCrear, trabajoDeLinteo(id)?.updatedAt)
    }

    /*
     * El primer formateo falla a propósito, y el segundo se corre a mano: así el linteo de crear queda
     * hecho antes de que exista la copia, y el único que puede dejar el estado nuevo es el re-linteo.
     */
    @Test
    fun `guardar la copia formateada vuelve a lintear el snippet sobre esa copia`() {
        printScript.formatResult = FormatResult.Failed("PrintScript no respondió")
        printScript.lintResult = LintResult.Linted(listOf(LintViolation("una-regla", "falta un espacio", 1, 1)))
        val id = guardarSnippet()
        esperarElFormateo(id)
        esperarElLinteo(id)
        assertEquals(LintStatus.NOT_COMPLIANT, estadoDeLinteo(id))

        printScript.formatResult = FormatResult.Formatted(FORMATEADO)
        printScript.lintResult = LintResult.Linted(emptyList())
        formatJob.run(id)

        esperar { trabajoDeLinteo(id)?.status == JobStatus.FINISHED }
        assertEquals(FORMATEADO, printScript.lastContent, "no se linteó la copia formateada")
        assertEquals(LintStatus.COMPLIANT, estadoDeLinteo(id))
    }

    @Test
    fun `si el formateo se rechaza no se vuelve a lintear`() {
        printScript.formatResult = FormatResult.Rejected("falta un ';'")

        val id = guardarSnippet()
        esperarElFormateo(id)

        // Sin copia formateada se sigue leyendo el original, que ya se linteó al crear
        verify(ledger).enqueue(id, JobKind.LINT)
    }

    @Test
    fun `borrar el snippet se lleva las dos versiones`() {
        val id = guardarSnippet()
        esperarElFormateo(id)

        snippets.delete(dueno, id)

        assertNull(asset.formatted(id), "quedó la versión formateada de un snippet borrado")
    }

    private fun guardarSnippet(): UUID {
        val creado = snippets.create(dueno, NewSnippet("Saludo", "Imprime 1", "printscript", "1.1", ORIGINAL))
        return assertIs<CreateSnippetResult.Created>(creado).snippet.id
    }

    /*
     * Espera al trabajo que encoló crear el snippet, termine como termine. No alcanza con "no está
     * RUNNING": recién creado está QUEUED con cero intentos, que es antes de correr y no después.
     */
    private fun esperarElFormateo(snippetId: UUID) {
        esperar { trabajo(snippetId)?.let { it.attempts >= 1 && it.status != JobStatus.RUNNING } ?: false }
    }

    private fun esperarElLinteo(snippetId: UUID) {
        esperar { trabajoDeLinteo(snippetId)?.let { it.attempts >= 1 && it.status != JobStatus.RUNNING } ?: false }
    }

    private fun trabajo(snippetId: UUID) = jobs.findById(SnippetJobId(snippetId, JobKind.FORMAT)).orElse(null)

    private fun trabajoDeLinteo(snippetId: UUID) = jobs.findById(SnippetJobId(snippetId, JobKind.LINT)).orElse(null)

    private fun estadoDeLinteo(snippetId: UUID) =
        assertIs<FindSnippetResult.Found>(snippets.find(dueno, snippetId)).snippet.lintStatus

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
        const val OTRO_FORMATEADO = "println(2);"
    }
}
