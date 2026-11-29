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
 * Publica la orden de formatear **un** snippet, y lo encola cuando el pedido es por un solo snippet.
 *
 * `enqueue` lo usa el `PUT` de un snippet: al guardar, la copia formateada quedó vieja, así que hay que
 * rehacerla. `publish` lo usan el expansor de un cambio de reglas y el barrido, que ya dejaron la fila.
 *
 * **Stream propio.** Un cambio de reglas de formateo expande cientos de órdenes, y no tienen que
 * ponerse delante de los tests de alguien que acaba de guardar un snippet y los está esperando.
 */
@Component
class FormatProducer(
    @Value("\${snippets.format-runs.stream}") stream: String,
    redis: RedisTemplate<String, String>,
    private val ledger: JobLedger,
) : RedisStreamProducer(stream, redis),
    JobOrders {
    override val kind = JobKind.FORMAT

    private val log = LoggerFactory.getLogger(javaClass)

    fun enqueue(snippetId: UUID) {
        try {
            ledger.enqueue(snippetId, JobKind.FORMAT)
        } catch (failure: DataAccessException) {
            return noSeEncolo(snippetId, failure)
        } catch (failure: TransactionException) {
            return noSeEncolo(snippetId, failure)
        }
        publish(snippetId)
    }

    override fun publish(snippetId: UUID) {
        runCatching { emit<String>(snippetId.toString()) }
            // La fila quedó en QUEUED, así que el barrido la levanta: se retrasa, no se pierde
            .onFailure { log.warn("No se pudo publicar el formateo del snippet {}", snippetId, it) }
    }

    // Se llama después del commit del update, con el snippet ya guardado: una excepción acá le daría
    // al usuario un 500 por un cambio que sí quedó. La copia formateada vieja ya se borró, así que lo
    // que se lee es el original, que es lo que el usuario acaba de escribir
    private fun noSeEncolo(
        snippetId: UUID,
        failure: Exception,
    ) {
        log.error("No se pudo encolar el formateo del snippet {}", snippetId, failure)
    }
}
