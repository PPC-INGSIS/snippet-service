package snippetsearcher.snippets.rules

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.test.context.TestPropertySource
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.asset.FakeAssetConfiguration
import snippetsearcher.snippets.jobs.JobKind
import snippetsearcher.snippets.jobs.JobStatus
import snippetsearcher.snippets.jobs.SnippetJobId
import snippetsearcher.snippets.jobs.SnippetJobRepository
import snippetsearcher.snippets.language.FormatResult
import snippetsearcher.snippets.language.LintResult
import snippetsearcher.snippets.language.RuleDefinition
import snippetsearcher.snippets.language.RuleKind
import snippetsearcher.snippets.language.RulesResult
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptClient
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import snippetsearcher.snippets.snippet.CreateSnippetResult
import snippetsearcher.snippets.snippet.LintStatus
import snippetsearcher.snippets.snippet.NewSnippet
import snippetsearcher.snippets.snippet.SnippetRepository
import snippetsearcher.snippets.snippet.SnippetService
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Cambiar una regla de linteo vuelve a lintear los snippets del usuario, en segundo plano (US 15).
 *
 * Va por la cola de verdad —el Redis del Testcontainer, el productor y el consumidor— porque lo que se
 * prueba es justamente que el cambio de regla deje trabajo encolado y que alguien lo haga.
 *
 * Stream y grupo propios, los dos: cada contexto de Spring registra sus consumidores en el grupo, y en
 * un grupo de Redis cada mensaje le llega a uno solo, así que sin esto el consumidor de otro contexto
 * se lleva el trabajo y este test espera un resultado que corrió en otro lado.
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
        "snippets.lint-runs.stream=snippets.lint-runs.relint",
        "snippets.rule-changes.stream=snippets.rule-changes.relint",
        "snippets.rule-changes.group=snippets-relint",
        "snippets.format-runs.stream=snippets.format-runs.relint",
        "snippets.format-runs.group=snippets-relint",
        "snippets.lint-runs.group=snippets-relint",
        "snippets.test-runs.stream=snippets.test-runs.relint",
        "snippets.test-runs.group=snippets-relint",
    ],
)
class RelintTest(
    @Autowired private val snippets: SnippetService,
    @Autowired private val repository: SnippetRepository,
    @Autowired private val rules: RuleService,
    @Autowired private val jobs: SnippetJobRepository,
    @Autowired private val printScript: FakePrintScriptClient,
    @Autowired private val redis: RedisTemplate<String, String>,
) {
    /*
     * Un dueno distinto por test. La base la comparten todos los tests de la clase, y el expansor
     * publica una orden por cada snippet **del dueno**: con un dueno fijo, un test ve los snippets que
     * dejaron los anteriores y los conteos dejan de ser deterministicos.
     */
    private val dueno = "auth0|ana-${UUID.randomUUID()}"

    private val otro = "auth0|beto-${UUID.randomUUID()}"

    @BeforeEach
    fun cargarElFake() {
        printScript.rulesResult = RulesResult.Found(listOf(RuleDefinition(REGLA, "Punto y coma", "1.0", true)))
        printScript.lintResult = LintResult.Linted(emptyList())
        // Crear encola el formateo, y guardar la copia encolaría un re-linteo que compite con el del test
        printScript.formatResult = FormatResult.Rejected("este test no formatea")
    }

    @Test
    fun `cambiar una regla de linteo deja los snippets del usuario pendientes y los relintea`() {
        val uno = guardarSnippet()
        val otro = guardarSnippet()

        rules.replace(dueno, RuleKind.LINT, listOf(UserRuleData(REGLA, active = true, value = null)))

        // Cada snippet es un mensaje, así que cada uno avanza por su cuenta
        esperar { trabajo(uno)?.status == JobStatus.FINISHED && trabajo(otro)?.status == JobStatus.FINISHED }
        assertEquals(LintStatus.COMPLIANT, estado(uno))
        assertEquals(LintStatus.COMPLIANT, estado(otro))
    }

    @Test
    fun `los snippets quedan pendientes antes de que el linteo corra`() {
        val id = guardarSnippet()
        // Que no termine: así se puede mirar el estado intermedio sin depender del timing
        printScript.lintResult = LintResult.Failed("PrintScript no respondió")

        rules.replace(dueno, RuleKind.LINT, listOf(UserRuleData(REGLA, active = true, value = null)))

        // Es lo que la UI muestra mientras el linteo corre: "which are still pending" de la US
        assertEquals(LintStatus.PENDING, estado(id))
    }

    @Test
    fun `el pedido publica un solo evento y el fan-out queda en segundo plano`() {
        val ids = listOf(guardarSnippet(), guardarSnippet(), guardarSnippet())
        val eventosAntes = largoDe(STREAM_EVENTOS)
        val ordenesAntes = largoDe(STREAM_ORDENES)

        rules.replace(dueno, RuleKind.LINT, listOf(UserRuleData(REGLA, active = true, value = null)))

        // Lo que el pedido del usuario paga: un XADD, no uno por snippet. Con 200 snippets, 200
        assertEquals(1, largoDe(STREAM_EVENTOS) - eventosAntes, "el pedido tendria que publicar un solo evento")

        // Y las ordenes aparecen despues, fuera del pedido: una por snippet
        esperar { ids.all { trabajo(it)?.status == JobStatus.FINISHED } }
        assertEquals(ids.size.toLong(), largoDe(STREAM_ORDENES) - ordenesAntes)
    }

    @Test
    fun `cambiar una regla de formateo no encola nada`() {
        val id = guardarSnippet()
        val linteoDeCrear = trabajo(id)?.updatedAt
        printScript.rulesResult = RulesResult.Found(listOf(RuleDefinition(REGLA_FORMATO, "Espacios", "1.0", true)))

        rules.replace(dueno, RuleKind.FORMAT, listOf(UserRuleData(REGLA_FORMATO, active = true, value = null)))

        // La regla sola no relintea: lo hace el formateo al guardar la copia, y acá el fake lo rechaza
        assertEquals(linteoDeCrear, trabajo(id)?.updatedAt, "se encoló un re-linteo por una regla de formateo")
    }

    @Test
    fun `un snippet de otro usuario no se toca`() {
        val mio = guardarSnippet()
        val ajeno = guardarSnippet(dueno = otro)
        val linteoDeCrear = trabajo(ajeno)?.updatedAt

        rules.replace(dueno, RuleKind.LINT, listOf(UserRuleData(REGLA, active = true, value = null)))

        esperar { trabajo(mio)?.status == JobStatus.FINISHED }
        assertEquals(linteoDeCrear, trabajo(ajeno)?.updatedAt, "se encoló el re-linteo de un snippet de otro usuario")
    }

    private fun guardarSnippet(dueno: String = this.dueno): UUID {
        val creado = snippets.create(dueno, NewSnippet("Saludo", "Imprime 1", "printscript", "1.1", "println(1);"))
        val id = assertIs<CreateSnippetResult.Created>(creado).snippet.id
        esperar { trabajo(id)?.let { it.attempts >= 1 && it.status != JobStatus.RUNNING } ?: false }
        return id
    }

    private fun trabajo(snippetId: UUID) = jobs.findById(SnippetJobId(snippetId, JobKind.LINT)).orElse(null)

    // Cuantos mensajes se publicaron en un stream. Se mide la diferencia y no el total, porque los
    // demas tests de la clase publican en los mismos
    private fun largoDe(stream: String): Long = redis.opsForStream<String, String>().size(stream) ?: 0

    private fun estado(snippetId: UUID) = repository.findById(snippetId).orElse(null)?.lintStatus

    /*
     * El trabajo corre en otro thread y pasa por dos colas: el evento y después la orden por snippet.
     * Cada salto puede esperar un ciclo de poll del StreamReceiver, así que el tope es generoso: en
     * una máquina libre tarda menos de un segundo, y en el runner del CI con 10 s se agotaba.
     * Un tope alto solo cuesta tiempo cuando el test ya está fallando.
     */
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

        const val REGLA = "mandatory-single-space-separation"
        const val REGLA_FORMATO = "space-before-colon"

        // Los mismos de @TestPropertySource, de arriba
        const val STREAM_EVENTOS = "snippets.rule-changes.relint"
        const val STREAM_ORDENES = "snippets.lint-runs.relint"
    }
}
