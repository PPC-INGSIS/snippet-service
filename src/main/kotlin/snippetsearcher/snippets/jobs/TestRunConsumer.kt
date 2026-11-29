package snippetsearcher.snippets.jobs

import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import snippetsearcher.snippets.testcase.TestRunJob
import java.util.UUID

/**
 * Toma los trabajos de correr los tests de un snippet.
 *
 * Es solo transporte: lee el id del mensaje y le pasa el trabajo a [TestRunJob]. En qué hilo corre y
 * por qué nada se escapa lo resuelve [JobStreamConsumer].
 */
@Component
class TestRunConsumer(
    @Value("\${snippets.test-runs.stream}") stream: String,
    @Value("\${snippets.test-runs.group}") group: String,
    redis: RedisTemplate<String, String>,
    private val job: TestRunJob,
) : JobStreamConsumer(stream, group, redis, "tests") {
    override fun handle(value: String) {
        job.run(UUID.fromString(value))
    }
}
