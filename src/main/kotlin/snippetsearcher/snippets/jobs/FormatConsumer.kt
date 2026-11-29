package snippetsearcher.snippets.jobs

import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import snippetsearcher.snippets.formatting.FormatJob
import java.util.UUID

/**
 * Toma los trabajos de formatear un snippet.
 *
 * Solo transporte: lee el id y le pasa el trabajo a [FormatJob]. En qué hilo corre y por qué nada se
 * escapa lo resuelve [JobStreamConsumer].
 */
@Component
class FormatConsumer(
    @Value("\${snippets.format-runs.stream}") stream: String,
    @Value("\${snippets.format-runs.group}") group: String,
    redis: RedisTemplate<String, String>,
    private val job: FormatJob,
) : JobStreamConsumer(stream, group, redis, "format") {
    override fun handle(value: String) {
        job.run(UUID.fromString(value))
    }
}
