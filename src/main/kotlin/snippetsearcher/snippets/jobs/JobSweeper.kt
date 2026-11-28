package snippetsearcher.snippets.jobs

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Vuelve a encolar los trabajos que quedaron a medias.
 *
 * Es la pieza que la cola de la cátedra no puede dar. La teórica dice que con Streams los mensajes
 * "can be retried without an ad hoc solution" (pág. 24), pero la librería que usamos se suscribe con
 * `receiveAutoAck`: **el mensaje se confirma al entregarse**, así que un consumidor que se cae a mitad
 * de camino no lo recupera y no queda nada en la lista de pendientes para reclamar. Sin esto, un
 * trabajo que se cortó queda `QUEUED` para siempre y el snippet, pendiente para siempre.
 *
 * Lo que encola es lo que la tabla dice que falta, que es la respuesta a la pregunta que la teórica
 * deja abierta (págs. 17 y 20: *"how do we know whether a 'Pending' task is executing or was never
 * marked 'Finished'?"*): el lease. Un `RUNNING` con `started_at` viejo es un consumidor que se murió;
 * uno reciente es alguien trabajando y no se toca.
 *
 * **Volver a encolar es inofensivo si el trabajo igual se estaba haciendo**: los dos consumidores
 * harían lo mismo y el resultado se sobreescribe. Por eso el lease puede ser generoso y errar del lado
 * de esperar.
 */
@Component
class JobSweeper(
    private val ledger: JobLedger,
    private val tests: TestRunProducer,
    private val lints: LintProducer,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        fixedDelayString = "\${snippets.jobs.sweep-interval}",
        // No en el arranque: el servicio recién levantado todavía no tiene consumidores suscriptos
        initialDelayString = "\${snippets.jobs.sweep-interval}",
    )
    fun sweep() {
        // Nada puede escaparse: si esto lanza, el scheduler de Spring deja de correrlo
        runCatching {
            val aMedias = ledger.stale()
            if (aMedias.isEmpty()) return@runCatching

            log.info("El barrido encontró {} trabajo(s) a medias", aMedias.size)
            aMedias.forEach { encolar(it.id.snippetId, it.id.kind) }
        }.onFailure { log.error("Falló el barrido de trabajos a medias", it) }
    }

    // El productor de cada tipo: encolar es escribir la fila y publicar el mensaje, lo mismo que la
    // primera vez. No hay un camino especial para un reintento
    private fun encolar(
        snippetId: UUID,
        kind: JobKind,
    ) {
        when (kind) {
            JobKind.TESTS -> tests.enqueue(snippetId)
            JobKind.LINT -> lints.relint(snippetId)
            // #37. Mientras no exista, un trabajo de formateo no se encola, así que nunca llega acá
            JobKind.FORMAT ->
                log.warn("No hay quién encole un trabajo {}: el snippet {} queda a medias", kind, snippetId)
        }
    }
}
