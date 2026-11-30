package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamProducer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import java.util.UUID

/**
 * Publica la orden de volver a lintear **un** snippet, y lo encola cuando el pedido es por un solo snippet.
 *
 * `enqueue` lo usa el trabajo de formateo: al guardar la copia formateada cambia lo que se lee, y el
 * estado de linteo tiene que ser el de ese contenido. `publish` lo usan el expansor de un cambio de
 * reglas y el barrido, que ya dejaron la fila. Es esa fila la que decide si hay trabajo: una orden
 * sobre un snippet sin trabajo encolado no hace nada, porque `JobLedger.take` no encuentra nada.
 *
 * El mensaje es el id y nada más: el consumidor lee el snippet y las reglas de la base, así que no
 * puede trabajar sobre datos viejos que viajaron en el mensaje.
 *
 * **Stream propio, separado del de los tests.** Un cambio de reglas se expande en cientos de órdenes,
 * y no tienen que ponerse delante de los tests de alguien que acaba de guardar un snippet y los espera.
 */
@Component
class LintProducer(
    @Value("\${snippets.lint-runs.stream}") stream: String,
    redis: RedisTemplate<String, String>,
    private val ledger: JobLedger,
) : RedisStreamProducer(stream, redis),
    JobOrders {
    override val kind = JobKind.LINT

    private val log = LoggerFactory.getLogger(javaClass)

    /** Deja el trabajo asentado y publica la orden. False si no se pudo asentar la fila. */
    fun enqueue(snippetId: UUID): Boolean {
        try {
            ledger.enqueue(snippetId, JobKind.LINT)
        } catch (failure: DataAccessException) {
            return noSeEncolo(snippetId, failure)
        } catch (failure: TransactionException) {
            return noSeEncolo(snippetId, failure)
        }
        publish(snippetId)
        return true
    }

    override fun publish(snippetId: UUID) {
        runCatching { emit<String>(snippetId.toString()) }
            // La fila quedó en QUEUED, así que el barrido la levanta: se retrasa, no se pierde
            .onFailure { log.warn("No se pudo publicar el re-linteo del snippet {}", snippetId, it) }
    }

    private fun noSeEncolo(
        snippetId: UUID,
        failure: Exception,
    ): Boolean {
        log.error("No se pudo encolar el re-linteo del snippet {}", snippetId, failure)
        return false
    }
}
