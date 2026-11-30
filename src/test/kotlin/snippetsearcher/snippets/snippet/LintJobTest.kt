package snippetsearcher.snippets.snippet

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.asset.FakeAssetConfiguration
import snippetsearcher.snippets.jobs.JobKind
import snippetsearcher.snippets.jobs.JobLedger
import snippetsearcher.snippets.jobs.JobStatus
import snippetsearcher.snippets.jobs.JobSweeper
import snippetsearcher.snippets.jobs.SnippetJob
import snippetsearcher.snippets.jobs.SnippetJobId
import snippetsearcher.snippets.jobs.SnippetJobRepository
import snippetsearcher.snippets.language.FormatResult
import snippetsearcher.snippets.language.LintResult
import snippetsearcher.snippets.language.LintViolation
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Qué pasa cuando el re-linteo de un snippet no sale bien, y cómo se recupera un trabajo colgado.
 *
 * Llama a `LintJob` derecho en vez de ir por la cola: lo que se prueba es la decisión de reintentar o
 * no, y eso tiene que ser determinístico y no depender de cuándo llega un mensaje. El camino completo
 * por Redis lo prueba `RelintTest`.
 *
 * **Contexto propio y no el de `RelintTest`**: los dos tienen un consumidor de linteo y un fake de
 * PrintScript, y el consumidor procesa en otro thread. Compartiendo contexto, los mensajes de uno se
 * procesaban con el fake que el otro acababa de configurar para fallar, y el que esperaba un resultado
 * se quedaba esperando. Con stream, grupo y fake propios, cada clase solo ve lo suyo.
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
        // Esta clase prueba los trabajos de punta a punta: necesita los consumidores, que en los tests están apagados
        "snippets.jobs.consumers-enabled=true",
        "snippets.lint-runs.stream=snippets.lint-runs.lintjob",
        "snippets.rule-changes.stream=snippets.rule-changes.lintjob",
        "snippets.rule-changes.group=snippets-lintjob",
        "snippets.format-runs.stream=snippets.format-runs.lintjob",
        "snippets.format-runs.group=snippets-lintjob",
        "snippets.lint-runs.group=snippets-lintjob",
        "snippets.test-runs.stream=snippets.test-runs.lintjob",
        "snippets.test-runs.group=snippets-lintjob",
    ],
)
class LintJobTest(
    @Autowired private val snippets: SnippetService,
    @Autowired private val repository: SnippetRepository,
    @Autowired private val ledger: JobLedger,
    @Autowired private val job: LintJob,
    @Autowired private val jobs: SnippetJobRepository,
    @Autowired private val printScript: FakePrintScriptClient,
) {
    // Como campo y no en el constructor: lo usan dos tests y el constructor ya está en el límite de
    // parámetros de detekt
    @Autowired
    private lateinit var sweeper: JobSweeper

    @BeforeEach
    fun cargarElFake() {
        printScript.lintResult = LintResult.Linted(emptyList())
        printScript.lintCalls = 0
        // Crear encola el formateo, y guardar la copia encolaría un re-linteo que compite con el del test
        printScript.formatResult = FormatResult.Rejected("este test no formatea")
    }

    @Test
    fun `si PrintScript no contesta, el snippet queda pendiente y el trabajo para reintentar`() {
        val id = guardarSnippet()
        printScript.lintResult = LintResult.Failed("PrintScript no respondió")

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        val trabajo = assertNotNull(trabajo(id))
        assertEquals(JobStatus.QUEUED, trabajo.status, "no hubo resultado: hay que volver a intentarlo")
        assertEquals(1, trabajo.attempts)
        assertNull(trabajo.startedAt, "un trabajo que no está corriendo no tiene lease")
        assertEquals(LintStatus.PENDING, estado(id), "sin resultado, el snippet sigue pendiente")
    }

    @Test
    fun `un snippet que rompe una regla no se reintenta`() {
        val id = guardarSnippet()
        printScript.lintResult = LintResult.Linted(listOf(LintViolation(REGLA, "falta un espacio", 1, 1)))

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        // NOT_COMPLIANT es un resultado, no una falla: reintentarlo daría lo mismo para siempre
        assertEquals(JobStatus.FINISHED, trabajo(id)?.status)
        assertEquals(LintStatus.NOT_COMPLIANT, estado(id))
    }

    @Test
    fun `un snippet que el lenguaje no puede lintear tampoco se reintenta`() {
        val id = guardarSnippet()
        printScript.lintResult = LintResult.Rejected("el código es demasiado grande")

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        assertEquals(JobStatus.FINISHED, trabajo(id)?.status, "el trabajo se hizo: la respuesta es que no se puede")
        assertEquals(LintStatus.FAILED, estado(id))
    }

    @Test
    fun `una orden repetida no vuelve a lintear un trabajo terminado`() {
        val id = guardarSnippet()
        // Crear el snippet ya lo lintea, sincronicamente: lo que se cuenta es lo que agrega el trabajo
        printScript.lintCalls = 0
        ledger.enqueue(id, JobKind.LINT)

        job.run(id)
        // La segunda orden llega por donde sea: dos cambios de reglas seguidos, o el barrido
        // republicando algo que el expansor ya habia publicado
        job.run(id)

        assertEquals(JobStatus.FINISHED, trabajo(id)?.status)
        // Lo que se cuida es no gastar PrintScript de mas: el resultado ya estaba
        assertEquals(1, printScript.lintCalls, "linteo dos veces el mismo trabajo")
    }

    @Test
    fun `el barrido vuelve a encolar un trabajo que quedo colgado`() {
        val id = guardarSnippet()
        // Un consumidor que lo tomó y se murió: quedó RUNNING y su lease venció
        jobs.save(SnippetJob(SnippetJobId(id, JobKind.LINT), JobStatus.RUNNING, 1, haceRato(), haceRato()))
        repository.updateLintStatus(id, LintStatus.PENDING)

        sweeper.sweep()

        // Vuelve a la cola y el consumidor lo hace: es el único camino por el que se recupera, porque
        // el mensaje original se confirmó solo al entregarse y no vuelve
        esperar { trabajo(id)?.status == JobStatus.FINISHED }
        assertEquals(LintStatus.COMPLIANT, estado(id))
    }

    @Test
    fun `un trabajo que falla siempre se agota aunque lo reencole el barrido`() {
        val id = guardarSnippet()
        printScript.lintResult = LintResult.Failed("PrintScript no responde nunca")
        ledger.enqueue(id, JobKind.LINT)
        // El primer intento, a mano: enqueue asienta la fila pero no publica nada
        job.run(id)

        /*
         * Los demás intentos los hace el consumidor de verdad: el barrido publica, y si el test además
         * llamara a job.run, los dos correrían el mismo trabajo a la vez y el resultado dependería de
         * quién llega primero. Por eso acá se espera al consumidor en vez de correrlo a mano.
         *
         * Si el barrido reiniciara los intentos, esto no terminaria nunca: se reintentaria cada lease
         * para siempre, que es justo lo que max-attempts existe para evitar.
         */
        (2..MAX_ATTEMPTS).forEach { intento ->
            envejecerElLease(id)
            sweeper.sweep()
            esperar {
                val trabajo = trabajo(id)
                trabajo != null && trabajo.attempts == intento && trabajo.status != JobStatus.RUNNING
            }
        }

        assertEquals(JobStatus.FAILED, trabajo(id)?.status, "el trabajo tendria que haberse agotado")
        // Y ya no se vuelve a intentar: el snippet queda pendiente, pero no gasta mas PrintScript
        printScript.lintResult = LintResult.Linted(emptyList())
        sweeper.sweep()
        job.run(id)
        assertEquals(JobStatus.FAILED, trabajo(id)?.status)
        // Y el snippet lo dice: sin esto quedaria en `pending` para siempre, que es lo unico que ve
        // el usuario, como si todavia fuera a pasar algo
        assertEquals(LintStatus.FAILED, estado(id))
    }

    // El consumidor que se muere antes de poder reintentar: el trabajo queda RUNNING con los intentos
    // agotados, retryLater no corre nunca, y es el barrido el que lo tiene que dar por perdido
    @Test
    fun `el barrido da por perdido un trabajo colgado que ya agoto sus intentos`() {
        val id = guardarSnippet()
        jobs.save(SnippetJob(SnippetJobId(id, JobKind.LINT), JobStatus.RUNNING, MAX_ATTEMPTS, haceRato(), haceRato()))
        repository.updateLintStatus(id, LintStatus.PENDING)

        sweeper.sweep()

        assertEquals(JobStatus.FAILED, trabajo(id)?.status)
        assertEquals(LintStatus.FAILED, estado(id))
    }

    @Test
    fun `cuando el linteo se da por perdido el snippet queda failed, no pendiente`() {
        val id = guardarSnippet()
        printScript.lintResult = LintResult.Failed("PrintScript no responde nunca")
        ledger.enqueue(id, JobKind.LINT)

        // Se agota por el camino del propio trabajo (retryLater), sin pasar por el barrido
        repeat(MAX_ATTEMPTS) { job.run(id) }

        assertEquals(JobStatus.FAILED, trabajo(id)?.status)
        // La tabla de trabajos es interna: FAILED en el snippet es lo que la UI muestra
        assertEquals(LintStatus.FAILED, estado(id))
    }

    @Test
    fun `el barrido no toca un trabajo que alguien esta haciendo`() {
        val id = guardarSnippet()
        // Tomado hace un instante: es alguien trabajando, no un consumidor muerto
        jobs.save(SnippetJob(SnippetJobId(id, JobKind.LINT), JobStatus.RUNNING, 1, Instant.now(), Instant.now()))

        sweeper.sweep()

        val trabajo = assertNotNull(trabajo(id))
        assertEquals(JobStatus.RUNNING, trabajo.status, "lo encoló de nuevo mientras lo estaban haciendo")
        assertEquals(1, trabajo.attempts, "le contó un intento a un trabajo que ya estaba corriendo")
    }

    private fun guardarSnippet(): UUID {
        val creado = snippets.create(DUENO, NewSnippet("Saludo", "Imprime 1", "printscript", "1.1", "println(1);"))
        return assertIs<CreateSnippetResult.Created>(creado).snippet.id
    }

    private fun trabajo(snippetId: UUID) = jobs.findById(SnippetJobId(snippetId, JobKind.LINT)).orElse(null)

    private fun estado(snippetId: UUID) = repository.findById(snippetId).orElse(null)?.lintStatus

    // Más viejo que el lease de 5 minutos del default
    private fun haceRato(): Instant = Instant.now().minusSeconds(600)

    // Deja el trabajo como si llevara rato esperando, para que el barrido lo vea
    private fun envejecerElLease(snippetId: UUID) {
        val trabajo = assertNotNull(trabajo(snippetId))
        trabajo.updatedAt = haceRato()
        trabajo.startedAt = trabajo.startedAt?.let { haceRato() }
        jobs.save(trabajo)
    }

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

        const val DUENO = "auth0|ana"

        // El default de snippets.jobs.max-attempts
        const val MAX_ATTEMPTS = 3
        const val REGLA = "mandatory-single-space-separation"
    }
}
