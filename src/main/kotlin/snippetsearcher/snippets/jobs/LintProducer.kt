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
        val ids = marcarPendientes(ownerId) ?: return
        if (ids.isEmpty()) return

        log.info("Se encoló el re-linteo de {} snippet(s) de un usuario", ids.size)
        ids.forEach { publish(it) }
    }

    /**
     * Marca pendientes los snippets del usuario y asienta un trabajo por cada uno.
     *
     * Devuelve null si falló la base: el pedido del usuario no se rompe por esto. Las dos escrituras
     * van juntas porque son el mismo paso —dejar el trabajo asentado— y las dos corren dentro del
     * pedido: el `UPDATE` es masivo y las filas de los trabajos van en una sola transacción, porque
     * con 200 snippets serían 200 commits antes de poder contestar.
     */
    private fun marcarPendientes(ownerId: String): List<UUID>? =
        try {
            snippets.markLintPending(ownerId, LintStatus.PENDING)
            val ids = snippets.idsOf(ownerId)
            ledger.enqueueAll(ids, JobKind.LINT)
            ids
        } catch (failure: DataAccessException) {
            noSeEncolo(ownerId, failure)
            null
        } catch (failure: TransactionException) {
            noSeEncolo(ownerId, failure)
            null
        }

    /**
     * Solo publica el mensaje, sin tocar la fila del trabajo. Lo usa el barrido, que ya la dejó lista.
     *
     * El mensaje es el id y nada más: el consumidor lee el snippet y las reglas de la base, así que no
     * puede trabajar sobre datos viejos que viajaron en el mensaje.
     */
    fun publish(snippetId: UUID) {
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
