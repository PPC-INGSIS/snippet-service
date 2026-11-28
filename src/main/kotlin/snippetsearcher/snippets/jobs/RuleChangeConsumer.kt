package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamConsumer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.connection.stream.ObjectRecord
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.stream.StreamReceiver
import org.springframework.stereotype.Component
import snippetsearcher.snippets.snippet.SnippetRepository

/**
 * Abre el evento de un cambio de reglas en una orden por snippet.
 *
 * Es el fan-out, y vive acá y no en el pedido del usuario para que el `PUT` publique un `XADD` en vez
 * de N. Que sea un consumidor aparte es lo que deja sumar otra reacción al mismo evento —una métrica,
 * una notificación— sin tocar nada de esto.
 *
 * **No es un eslabón crítico.** Las filas de los trabajos ya las escribió el productor dentro del
 * pedido, así que si esto no corre, el barrido levanta los `QUEUED` igual: se retrasa hasta un minuto,
 * no se pierde. Por eso acá no hace falta ningún reintento propio.
 *
 * **Publica para todos los snippets del usuario, sin filtrar por estado.** Un snippet creado después
 * del evento no tiene fila de trabajo, y la orden sobre él no hace nada: `JobLedger.take` no encuentra
 * trabajo y el consumidor corta ahí. Es más barato que una consulta que cruce trabajos con dueños.
 *
 * **Nada puede escaparse de `onMessage`.** La librería se suscribe con `Flux.subscribe` sin manejador
 * de error: una excepción no corta este mensaje sino **la suscripción entera**.
 */
@Component
class RuleChangeConsumer(
    @Value("\${snippets.rule-changes.stream}") stream: String,
    @Value("\${snippets.rule-changes.group}") group: String,
    redis: RedisTemplate<String, String>,
    private val snippets: SnippetRepository,
    private val events: RuleChangeEvents,
    private val lints: LintProducer,
) : RedisStreamConsumer<String>(stream, group, redis) {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun options(): StreamReceiver.StreamReceiverOptions<String, ObjectRecord<String, String>> =
        StreamReceiver.StreamReceiverOptions
            .builder()
            .targetType(String::class.java)
            .build()

    override fun onMessage(record: ObjectRecord<String, String>) {
        runCatching {
            val event = events.read(record.value)
            if (event == null) {
                log.warn("Se descartó un cambio de reglas que no se pudo leer: {}", record.value)
                return@runCatching
            }
            expandir(event)
        }.onFailure { log.error("No se pudo expandir el cambio de reglas '{}'", record.value, it) }
    }

    private fun expandir(event: RuleChangeEvent) {
        val ids = snippets.idsOf(event.ownerId)
        log.info("Se expandió un cambio de reglas {} en {} orden(es)", event.kind, ids.size)

        when (event.kind) {
            JobKind.LINT -> ids.forEach { lints.publish(it) }
            // #37
            JobKind.FORMAT -> log.warn("No hay quién expanda un cambio de reglas {}", event.kind)
            // Los tests no se encolan por un cambio de reglas, así que este evento no existe
            JobKind.TESTS -> log.warn("Un cambio de reglas no puede ser de tipo {}", event.kind)
        }
    }
}
