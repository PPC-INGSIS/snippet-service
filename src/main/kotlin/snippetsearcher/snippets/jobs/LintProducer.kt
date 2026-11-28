package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamProducer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import snippetsearcher.snippets.snippet.LintStatus
import snippetsearcher.snippets.snippet.RelintQueue
import snippetsearcher.snippets.snippet.SnippetRepository
import java.util.UUID

/**
 * Encola el re-linteo de los snippets de un usuario: los marca pendientes, asienta un trabajo por
 * snippet y publica un mensaje por cada uno.
 *
 * **Un mensaje por snippet y no uno por usuario**, como pide el ticket: así cada snippet avanza, falla
 * y se reintenta por su cuenta, y el que falla siempre no frena a los demás. Con un mensaje por
 * usuario, el consumidor que lo tomara tendría que hacer todo el lote y una falla a la mitad dejaría
 * el resto sin hacer.
 *
 * **Marcar pendiente va primero y en una sola sentencia.** Es lo que la UI muestra mientras el linteo
 * corre (US 15: "which are still pending"), y si el usuario mira entre el marcado y el mensaje, ve
 * pendiente, que es la verdad. Al revés —publicar y después marcar— un consumidor rápido podría
 * terminar antes del marcado y que el `UPDATE` masivo le pise el resultado con PENDING.
 *
 * **Nada de esto puede hacer fallar el pedido del usuario.** Se llama después de guardar las reglas:
 * una excepción acá le daría un 500 por un cambio que sí quedó. Lo mismo que hace `SnippetLinter`.
 */
@Component
class LintProducer(
    @Value("\${snippets.lint-runs.stream}") stream: String,
    redis: RedisTemplate<String, String>,
    private val snippets: SnippetRepository,
    private val ledger: JobLedger,
) : RedisStreamProducer(stream, redis),
    RelintQueue {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun relintAll(ownerId: String) {
        val ids =
            try {
                snippets.markLintPending(ownerId, LintStatus.PENDING)
                snippets.idsOf(ownerId)
            } catch (failure: DataAccessException) {
                return noSeEncolo(ownerId, failure)
            } catch (failure: TransactionException) {
                return noSeEncolo(ownerId, failure)
            }

        if (ids.isEmpty()) return
        log.info("Se encolo el re-linteo de {} snippet(s) de un usuario", ids.size)
        ids.forEach { relint(it) }
    }

    /** Encola el re-linteo de un solo snippet. Lo usa el barrido con lo que quedó a medias. */
    fun relint(snippetId: UUID) {
        try {
            ledger.enqueue(snippetId, JobKind.LINT)
        } catch (failure: DataAccessException) {
            return noSeEncolo(snippetId, failure)
        } catch (failure: TransactionException) {
            return noSeEncolo(snippetId, failure)
        }

        // El mensaje es el id y nada más: el consumidor lee el snippet y las reglas de la base, así
        // que no puede trabajar sobre datos viejos que viajaron en el mensaje
        runCatching { emit<String>(snippetId.toString()) }
            .onFailure { log.warn("No se pudo publicar el re-linteo del snippet {}", snippetId, it) }
    }

    // El snippet queda PENDING, que es la verdad: su linteo no se hizo. El barrido no lo va a levantar
    // si no quedó la fila del trabajo, así que se arregla al próximo cambio de reglas o del snippet
    private fun noSeEncolo(
        de: Any,
        failure: Exception,
    ) {
        log.error("No se pudo encolar el re-linteo de {}", de, failure)
    }
}
