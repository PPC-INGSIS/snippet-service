package snippetsearcher.snippets.jobs

import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import snippetsearcher.snippets.snippet.LintJob
import java.util.UUID

/**
 * Toma los trabajos de volver a lintear un snippet.
 *
 * Es solo transporte: lee el id del mensaje y le pasa el trabajo a [LintJob]. En qué hilo corre y por
 * qué nada se escapa lo resuelve [JobStreamConsumer].
 *
 * **Stream propio, separado del de los tests.** Un cambio de regla encola un mensaje por snippet del
 * usuario —pueden ser cientos— y no tienen que ponerse delante de los tests de alguien que acaba de
 * guardar un snippet y está esperando verlos.
 */
@Component
class LintConsumer(
    @Value("\${snippets.lint-runs.stream}") stream: String,
    @Value("\${snippets.lint-runs.group}") group: String,
    redis: RedisTemplate<String, String>,
    private val job: LintJob,
) : JobStreamConsumer(stream, group, redis, "lint") {
    override fun handle(value: String) {
        job.run(UUID.fromString(value))
    }
}
