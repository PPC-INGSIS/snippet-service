package snippetsearcher.snippets.jobs

import org.austral.ingsis.redis.RedisStreamConsumer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.data.redis.connection.stream.ObjectRecord
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.stream.StreamReceiver
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Un consumidor de Redis Streams que procesa cada mensaje en un hilo propio, no en el de Lettuce.
 *
 * **Por qué.** La librería de la cátedra se suscribe con `flow.subscribe(this::onMessage)` sin cambiar
 * de hilo, así que `onMessage` corre en un hilo del event loop de Lettuce: los pocos hilos (tantos como
 * CPUs) que llevan y traen los mensajes de **todas** las conexiones con Redis. Hacer ahí algo que
 * bloquea tiene dos costos:
 *
 * - **Deadlock** si el trabajo usa Redis: un `XADD` con `RedisTemplate` espera una respuesta que tiene
 *   que entregar el event loop de su conexión, y si ese hilo es justo este, nadie la entrega. Termina en
 *   `Redis command timed out` a los 60 s. Pasaba al expandir un cambio de reglas (#102), y solo con
 *   pocas CPUs: en el CI y en las VMs, no en una notebook.
 * - **Todo Redis se frena** mientras el trabajo corre (JPA, PrintScript, el asset service), porque ese
 *   hilo no atiende a las demás conexiones. La documentación de Lettuce pide no bloquearlo nunca.
 *
 * **Cómo.** `onMessage` solo pasa el valor a un hilo propio y vuelve. Un hilo por consumidor, así cada
 * cola sigue procesando de a un mensaje por vez, que es lo que dosifica las llamadas a PrintScript.
 *
 * **No se pierde nada que antes no se perdiera:** la librería confirma el mensaje al entregarlo
 * (`receiveAutoAck`), así que ya estaba confirmado. Si el proceso muere con mensajes en este hilo, la
 * tabla de trabajos y el barrido los recuperan, igual que antes.
 */
abstract class JobStreamConsumer(
    stream: String,
    group: String,
    redis: RedisTemplate<String, String>,
    workerName: String,
) : RedisStreamConsumer<String>(stream, group, redis),
    DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)

    // Daemon: un hilo de trabajo no tiene que impedir que la JVM termine
    private val worker: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "job-$workerName").apply { isDaemon = true } }

    /** Lo que se hace con cada mensaje. Corre en el hilo propio del consumidor, nunca en el de Lettuce. */
    protected abstract fun handle(value: String)

    final override fun options(): StreamReceiver.StreamReceiverOptions<String, ObjectRecord<String, String>> =
        StreamReceiver.StreamReceiverOptions
            .builder()
            .targetType(String::class.java)
            .onErrorResume { failure ->
                log.warn("Fallo la lectura de {}: se reintenta en 1 s", streamKey, failure)
                Mono.delay(Duration.ofSeconds(1)).then()
            }
            .build()

    /**
     * Nada puede escaparse de acá: la librería se suscribe sin manejador de error, y una excepción no
     * corta este mensaje sino la suscripción entera. Por eso el `runCatching` adentro del hilo, y el
     * `catch` del rechazo, que pasa si llega un mensaje mientras el contexto se está cerrando.
     */
    final override fun onMessage(record: ObjectRecord<String, String>) {
        val value = record.value
        try {
            worker.execute {
                runCatching { handle(value) }
                    .onFailure { log.error("No se pudo procesar el mensaje '{}' de {}", value, streamKey, it) }
            }
        } catch (rejected: RejectedExecutionException) {
            log.warn("Se descartó el mensaje '{}' de {}: el consumidor se está cerrando", value, streamKey, rejected)
        }
    }

    // Al cerrar el contexto: sin esto, cada contexto de los tests dejaría su hilo vivo
    override fun destroy() {
        worker.shutdownNow()
    }
}
