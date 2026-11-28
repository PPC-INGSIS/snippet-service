package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamConsumer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.connection.stream.ObjectRecord
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.stream.StreamReceiver
import org.springframework.stereotype.Component
import snippetsearcher.snippets.snippet.LintJob
import java.util.UUID

/**
 * Toma los trabajos de volver a lintear un snippet.
 *
 * Es solo transporte: lee el id del mensaje y le pasa el trabajo a [LintJob].
 *
 * **Stream propio, separado del de los tests.** Un cambio de regla encola un mensaje por snippet del
 * usuario —pueden ser cientos— y no tienen que ponerse delante de los tests de alguien que acaba de
 * guardar un snippet y está esperando verlos.
 *
 * **Nada puede escaparse de `onMessage`.** La librería de la cátedra se suscribe con
 * `Flux.subscribe(consumer)` sin manejador de error: una excepción que se escape no corta este mensaje
 * sino **la suscripción entera**, y el consumidor deja de procesar todo lo que venga después. Es lo
 * único que hace que un snippet que falla no frene a los demás.
 */
@Component
class LintConsumer(
    @Value("\${snippets.lint-runs.stream}") stream: String,
    @Value("\${snippets.lint-runs.group}") group: String,
    redis: RedisTemplate<String, String>,
    private val job: LintJob,
) : RedisStreamConsumer<String>(stream, group, redis) {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun options(): StreamReceiver.StreamReceiverOptions<String, ObjectRecord<String, String>> =
        StreamReceiver.StreamReceiverOptions
            .builder()
            .targetType(String::class.java)
            .build()

    override fun onMessage(record: ObjectRecord<String, String>) {
        runCatching { job.run(UUID.fromString(record.value)) }
            .onFailure { log.error("No se pudo procesar el re-linteo de '{}'", record.value, it) }
    }
}
