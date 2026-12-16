package snippetsearcher.snippets.snippet

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.CannotCreateTransactionException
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
import snippetsearcher.snippets.language.RuleKind
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import snippetsearcher.snippets.rules.SavedRule
import snippetsearcher.snippets.rules.SavedRuleId
import snippetsearcher.snippets.rules.SavedRuleRepository
import snippetsearcher.snippets.rules.UserRuleData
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
@MockitoSpyBean(types = [SnippetRepository::class])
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

    @Autowired
    private lateinit var savedRules: SavedRuleRepository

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

    @Test
    fun `un dueno sin reglas activas se lintea sin reglas`() {
        val dueno = "auth0|lint-${UUID.randomUUID()}"
        guardarReglas(dueno, RuleKind.LINT, UserRuleData("identifier_format", false, "camel case"))
        val id = guardarSnippet(dueno)
        printScript.lastLintRules = null

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        assertEquals(emptyMap(), printScript.lastLintRules)
        assertEquals(LintStatus.COMPLIANT, estado(id))
    }

    @Test
    fun `se lintea con las reglas activas de linteo del dueno y la version y el contenido del snippet`() {
        val dueno = "auth0|lint-${UUID.randomUUID()}"
        guardarReglas(
            dueno,
            RuleKind.LINT,
            UserRuleData("identifier_format", true, "camel case"),
            UserRuleData("mandatory-variable-or-literal-in-println", true, null),
            UserRuleData("inactiva", false, "x"),
        )
        guardarReglas(dueno, RuleKind.FORMAT, UserRuleData("if-indent", true, 4))
        guardarReglas("auth0|otro-${UUID.randomUUID()}", RuleKind.LINT, UserRuleData("de-otro", true, "y"))
        val id = guardarSnippet(dueno)
        printScript.lastLintRules = null

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        assertEquals(
            mapOf("identifier_format" to "camel case", "mandatory-variable-or-literal-in-println" to true),
            printScript.lastLintRules,
        )
        assertEquals("1.1", printScript.lastVersion)
        assertEquals("println(1);", printScript.lastContent)
    }

    @Test
    fun `si la base falla al guardar el estado, el trabajo queda para reintentar`() {
        val id = guardarSnippet()
        fallarAlGuardarElEstadoCon(DataAccessResourceFailureException("connection reset"))

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        val trabajo = assertNotNull(trabajo(id))
        assertEquals(JobStatus.QUEUED, trabajo.status)
        assertEquals(1, trabajo.attempts)
    }

    // Sin conexión Spring no lanza DataAccessException sino esta, que no es una DataAccessException
    @Test
    fun `si la base no da conexion al guardar el estado, el trabajo queda para reintentar`() {
        val id = guardarSnippet()
        fallarAlGuardarElEstadoCon(CannotCreateTransactionException("connection refused"))

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        val trabajo = assertNotNull(trabajo(id))
        assertEquals(JobStatus.QUEUED, trabajo.status)
        assertEquals(1, trabajo.attempts)
    }

    @Test
    fun `un snippet que rompe reglas guarda sus violaciones`() {
        val id = guardarSnippet()
        val violacion = LintViolation(REGLA, "falta un espacio", 1, 1)
        printScript.lintResult = LintResult.Linted(listOf(violacion))

        ledger.enqueue(id, JobKind.LINT)
        job.run(id)

        assertEquals(listOf(violacion), violaciones(id))
    }

    @Test
    fun `sin violaciones, rechazado o con PrintScript caido no quedan violaciones guardadas`() {
        listOf(
            LintResult.Linted(emptyList()),
            LintResult.Rejected("el código es demasiado grande"),
            LintResult.Failed("PrintScript no respondió"),
        ).forEach { resultado ->
            val id = guardarSnippet()
            repository.updateLint(id, LintStatus.NOT_COMPLIANT, listOf(LintViolation(REGLA, "vieja", 1, 1)))
            printScript.lintResult = resultado

            ledger.enqueue(id, JobKind.LINT)
            job.run(id)

            assertEquals(emptyList(), violaciones(id), "quedaron violaciones con $resultado")
        }
    }

    private fun guardarSnippet(dueno: String = DUENO): UUID {
        val creado = snippets.create(dueno, NewSnippet("Saludo", "Imprime 1", "printscript", "1.1", "println(1);"))
        val id = assertIs<CreateSnippetResult.Created>(creado).snippet.id
        esperar { trabajo(id)?.let { it.attempts >= 1 && it.status != JobStatus.RUNNING } ?: false }
        return id
    }

    private fun guardarReglas(
        dueno: String,
        kind: RuleKind,
        vararg reglas: UserRuleData,
    ) = savedRules.replace(
        dueno,
        LENGUAJE,
        kind,
        reglas.map { SavedRule(SavedRuleId(dueno, LENGUAJE, kind, it.id), it.active, it.value) },
    )

    // Los matchers de Mockito devuelven null y Kotlin no lo acepta acá: el valor después de ?: no se usa
    private fun fallarAlGuardarElEstadoCon(falla: RuntimeException) =
        doThrow(falla)
            .`when`(repository)
            .updateLint(any() ?: UUID(0, 0), any() ?: LintStatus.PENDING, any() ?: emptyList())

    private fun trabajo(snippetId: UUID) = jobs.findById(SnippetJobId(snippetId, JobKind.LINT)).orElse(null)

    private fun estado(snippetId: UUID) = repository.findById(snippetId).orElse(null)?.lintStatus

    private fun violaciones(snippetId: UUID) = repository.findById(snippetId).orElse(null)?.lintViolations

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
        const val LENGUAJE = "printscript"

        // El default de snippets.jobs.max-attempts
        const val MAX_ATTEMPTS = 3
        const val REGLA = "mandatory-single-space-separation"
    }
}
