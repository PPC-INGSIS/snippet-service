package snippetsearcher.snippets.jobs

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * El estado de los trabajos en segundo plano. Solo la base, nada de hacerlos.
 *
 * Aparte de quien los ejecuta por dos razones. Una de diseño: esto es el registro y eso es el trabajo.
 * Y una concreta: quien ejecuta necesita servicios que, a su vez, encolan trabajos, así que con todo
 * en una clase el grafo de beans queda circular y Spring no arranca.
 */
@Service
class JobLedger(
    private val jobs: SnippetJobRepository,
    transactionManager: PlatformTransactionManager,
    @Value("\${snippets.jobs.max-attempts}") private val maxAttempts: Int,
    @Value("\${snippets.jobs.lease}") private val lease: Duration,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Programática y no con @Transactional: estos métodos se llaman entre sí desde el que ejecuta el
    // trabajo, y cada uno tiene que commitear por su cuenta para que lo parcial se vea en el momento
    private val transactions = TransactionTemplate(transactionManager)

    /** Deja asentado que hay trabajo por hacer. Se escribe **antes** de publicar el mensaje. */
    fun enqueue(
        snippetId: UUID,
        kind: JobKind,
    ) {
        transactions.executeWithoutResult {
            val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null)
            if (job == null) {
                jobs.save(SnippetJob(SnippetJobId(snippetId, kind), JobStatus.QUEUED, 0, null, clock.instant()))
            } else {
                // Encolar de nuevo reinicia los intentos: lo que falló antes era con otros datos
                job.status = JobStatus.QUEUED
                job.attempts = 0
                job.startedAt = null
                job.updatedAt = clock.instant()
            }
        }
    }

    /** Pasa el trabajo a RUNNING y cuenta el intento. False si no hay trabajo que hacer. */
    fun take(
        snippetId: UUID,
        kind: JobKind,
    ): Boolean =
        transactions.execute {
            val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null) ?: return@execute false
            if (job.status == JobStatus.FAILED) {
                log.info("No se hizo el trabajo {} del snippet {}: ya estaba agotado", kind, snippetId)
                return@execute false
            }
            job.status = JobStatus.RUNNING
            job.attempts += 1
            job.startedAt = clock.instant()
            job.updatedAt = clock.instant()
            true
        }

    /**
     * Da el trabajo por hecho, **salvo que mientras corría se haya encolado otro**.
     *
     * Si el estado ya no es RUNNING es porque hubo un `enqueue` en el medio —otro cambio del snippet o
     * de las reglas— y esa fila es de un trabajo nuevo que todavía no corrió. Pisarla con FINISHED lo
     * perdería: el barrido busca QUEUED y RUNNING, así que no lo volvería a encolar nunca.
     */
    fun finish(
        snippetId: UUID,
        kind: JobKind,
    ) {
        transactions.executeWithoutResult {
            val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null) ?: return@executeWithoutResult
            if (job.status != JobStatus.RUNNING) {
                log.info("El trabajo {} del snippet {} se hizo, pero ya hay otro encolado", kind, snippetId)
                return@executeWithoutResult
            }
            job.status = JobStatus.FINISHED
            job.startedAt = null
            job.updatedAt = clock.instant()
        }
    }

    /**
     * El trabajo no se pudo hacer: queda para reintentar, salvo que se hayan agotado los intentos.
     *
     * Volver a QUEUED no republica el mensaje —ese ya se confirmó solo al entregarse— sino que deja la
     * fila lista para el barrido. Hasta entonces el estado dice la verdad: hay trabajo sin hacer.
     */
    fun retryLater(
        snippetId: UUID,
        kind: JobKind,
        motivo: String,
    ) {
        val agotado =
            transactions.execute {
                val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null) ?: return@execute null
                // Igual que en finish: si ya no está RUNNING, la fila es de un trabajo nuevo
                if (job.status != JobStatus.RUNNING) return@execute null
                job.startedAt = null
                job.updatedAt = clock.instant()
                val agotado = job.attempts >= maxAttempts
                job.status = if (agotado) JobStatus.FAILED else JobStatus.QUEUED
                agotado
            }

        if (agotado == null) {
            log.info("El trabajo {} del snippet {} no se pudo hacer, y ya hay otro encolado", kind, snippetId)
        } else if (agotado) {
            log.warn(
                "Se agotaron los {} intentos del trabajo {} del snippet {}: {}",
                maxAttempts,
                kind,
                snippetId,
                motivo,
            )
        } else {
            log.info("Quedó para reintentar el trabajo {} del snippet {}: {}", kind, snippetId, motivo)
        }
    }

    /** Si hay trabajo de este tipo sin terminar para el snippet. */
    fun pending(
        snippetId: UUID,
        kind: JobKind,
    ): Boolean = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null)?.status?.pendiente ?: false

    /**
     * Los trabajos que hay que volver a encolar: nadie los tomó, o quien los tomó se murió.
     *
     * El lease es lo que distingue "lo está haciendo alguien ahora" de "quedó colgado", que es la
     * pregunta que la teórica deja abierta (pág. 17 y 20).
     */
    fun stale(): List<SnippetJob> = jobs.aMedias(clock.instant().minus(lease))
}
