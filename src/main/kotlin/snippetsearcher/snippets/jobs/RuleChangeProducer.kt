package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamProducer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import snippetsearcher.snippets.language.RuleKind
import snippetsearcher.snippets.rules.RuleChanges
import snippetsearcher.snippets.snippet.LintStatus
import snippetsearcher.snippets.snippet.SnippetRepository

/**
 * Publica el evento de que un usuario cambió sus reglas, después de dejar el trabajo asentado.
 *
 * **Las filas de los trabajos se escriben acá, en el pedido del usuario, y no en el expansor.** Es lo
 * que mantiene al barrido como red: si el expansor se muere a mitad de publicar las órdenes, las filas
 * ya existen y el barrido las levanta. Si las escribiera el expansor, los snippets que le faltaron no
 * tendrían fila, y el barrido solo ve filas: quedarían invisibles hasta el próximo cambio de reglas.
 *
 * **Un solo `XADD`**, y el fan-out por snippet queda en segundo plano. Antes el pedido publicaba uno
 * por snippet: con 200 snippets eran 200 antes de poder contestar.
 *
 * **Marcar pendiente va primero y en una sola sentencia.** Es lo que la UI muestra mientras el linteo
 * corre (US 15: "which are still pending"), y si el usuario mira entre el marcado y el evento, ve
 * pendiente, que es la verdad. Al revés, un consumidor rápido podría terminar antes del marcado y que
 * el `UPDATE` masivo le pise el resultado con PENDING.
 *
 * **Nada de esto puede hacer fallar el pedido del usuario.** Se llama después de guardar las reglas:
 * una excepción acá le daría un 500 por un cambio que sí quedó.
 */
@Component
class RuleChangeProducer(
    @Value("\${snippets.rule-changes.stream}") stream: String,
    redis: RedisTemplate<String, String>,
    private val snippets: SnippetRepository,
    private val ledger: JobLedger,
    private val events: RuleChangeEvents,
) : RedisStreamProducer(stream, redis),
    RuleChanges {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun changed(
        ownerId: String,
        kind: RuleKind,
    ) {
        when (kind) {
            RuleKind.LINT -> relintAll(ownerId)
            // #37: el formateo automático todavía no existe, así que un cambio de reglas de formateo
            // no deja trabajo pendiente. Publicar un evento que nadie expande sería ruido
            RuleKind.FORMAT -> Unit
        }
    }

    private fun relintAll(ownerId: String) {
        val cuantos = asentar(ownerId) ?: return
        if (cuantos == 0) return

        log.info("Se encoló el re-linteo de {} snippet(s) de un usuario", cuantos)
        publicar(RuleChangeEvent(ownerId, JobKind.LINT))
    }

    /** Marca pendientes los snippets del usuario y asienta un trabajo por cada uno. Null si falló la base. */
    private fun asentar(ownerId: String): Int? =
        try {
            snippets.markLintPending(ownerId, LintStatus.PENDING)
            val ids = snippets.idsOf(ownerId)
            // Las filas en una sola transacción: esto corre dentro del pedido del usuario
            ledger.enqueueAll(ids, JobKind.LINT)
            ids.size
        } catch (failure: DataAccessException) {
            noSeEncolo(ownerId, failure)
            null
        } catch (failure: TransactionException) {
            noSeEncolo(ownerId, failure)
            null
        }

    private fun publicar(event: RuleChangeEvent) {
        runCatching { emit<String>(events.write(event)) }
            // Las filas quedaron en QUEUED, así que el barrido las levanta: se retrasa, no se pierde
            .onFailure { log.warn("No se pudo publicar el cambio de reglas de un usuario", it) }
    }

    // Sin la fila no hay trabajo, y ni el barrido lo encuentra: los snippets quedan PENDING, que es la
    // verdad, y se arregla al próximo cambio de reglas o del snippet
    private fun noSeEncolo(
        ownerId: String,
        failure: Exception,
    ) {
        log.error("No se pudo encolar el re-linteo de los snippets de {}", ownerId, failure)
    }
}
