package snippetsearcher.snippets.testcase

import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.util.UUID

/**
 * Cómo salió cada test la última vez que corrió.
 *
 * Aparte del registro de trabajos (`JobLedger`) porque son dos cosas distintas: el trabajo es por
 * snippet y es genérico —correr los tests, lintear y formatear usan el mismo— y esto es el resultado
 * por test, que existe solo para los tests.
 *
 * Cada guardado va en su propia transacción: un trabajo cortado por la mitad deja ver lo que ya corrió.
 */
@Service
class TestCaseResultStore(
    private val results: TestCaseResultRepository,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val transactions = TransactionTemplate(transactionManager)

    /** Guarda cómo salió un test. Se sobreescribe: es el último resultado, no un historial. */
    fun save(
        testCaseId: UUID,
        passed: Boolean,
        outputs: List<String>,
        error: String?,
    ) {
        transactions.executeWithoutResult {
            val existente = results.findById(testCaseId).orElse(null)
            if (existente == null) {
                results.save(TestCaseResult(testCaseId, passed, outputs, error, clock.instant()))
            } else {
                existente.passed = passed
                existente.outputs = outputs
                existente.error = error
                existente.ranAt = clock.instant()
            }
        }
    }

    /**
     * Olvida el resultado de un test.
     *
     * Se llama al editarlo: si cambiaron sus inputs o lo que espera, el resultado guardado es de otro
     * test. Mostrar "pasó" al lado de un test que acaba de cambiar es peor que no mostrar nada.
     */
    fun forget(testCaseId: UUID) {
        transactions.executeWithoutResult { results.deleteById(testCaseId) }
    }

    fun of(testCaseIds: List<UUID>): Map<UUID, TestCaseResult> =
        results.findAllById(testCaseIds).associateBy { it.testCaseId }
}
