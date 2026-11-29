package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamProducer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Publica la orden de volver a lintear **un** snippet.
 *
 * Solo publica: la fila del trabajo la escribió antes quien lo encoló —el productor del evento, dentro
 * del pedido del usuario, o el barrido— y es esa fila la que decide si hay trabajo. Por eso una orden
 * sobre un snippet sin trabajo encolado no hace nada: `JobLedger.take` no encuentra nada y corta ahí.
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
) : RedisStreamProducer(stream, redis),
    JobOrders {
    override val kind = JobKind.LINT

    private val log = LoggerFactory.getLogger(javaClass)

    override fun publish(snippetId: UUID) {
        runCatching { emit<String>(snippetId.toString()) }
            // La fila quedó en QUEUED, así que el barrido la levanta: se retrasa, no se pierde
            .onFailure { log.warn("No se pudo publicar el re-linteo del snippet {}", snippetId, it) }
    }
}
