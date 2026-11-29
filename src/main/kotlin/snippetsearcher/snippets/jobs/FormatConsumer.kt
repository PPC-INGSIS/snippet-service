package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamConsumer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.connection.stream.ObjectRecord
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.stream.StreamReceiver
import org.springframework.stereotype.Component
import snippetsearcher.snippets.formatting.FormatJob
import java.util.UUID

/**
 * Toma los trabajos de formatear un snippet.
 *
 * Solo transporte: lee el id y le pasa el trabajo a [FormatJob].
 *
 * **Nada puede escaparse de `onMessage`.** La librería se suscribe con `Flux.subscribe` sin manejador
 * de error: una excepción no corta este mensaje sino **la suscripción entera**, y el consumidor deja de
 * procesar todo lo que venga después.
 */
@Component
class FormatConsumer(
    @Value("\${snippets.format-runs.stream}") stream: String,
    @Value("\${snippets.format-runs.group}") group: String,
    redis: RedisTemplate<String, String>,
    private val job: FormatJob,
) : RedisStreamConsumer<String>(stream, group, redis) {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun options(): StreamReceiver.StreamReceiverOptions<String, ObjectRecord<String, String>> =
        StreamReceiver.StreamReceiverOptions
            .builder()
            .targetType(String::class.java)
            .build()

    override fun onMessage(record: ObjectRecord<String, String>) {
        runCatching { job.run(UUID.fromString(record.value)) }
            .onFailure { log.error("No se pudo procesar el formateo de '{}'", record.value, it) }
    }
}
