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
    private val gaveUp: List<JobGaveUp>,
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

    /**
     * Encola varios de una, en una sola transacción.
     *
     * Para el re-linteo de todos los snippets de un usuario, que corre dentro de su pedido: con una
     * transacción por snippet, 200 snippets son 200 commits antes de poder contestarle.
     */
    fun enqueueAll(
        snippetIds: List<UUID>,
        kind: JobKind,
    ) {
        if (snippetIds.isEmpty()) return
        transactions.executeWithoutResult {
            snippetIds.forEach { snippetId ->
                val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null)
                if (job == null) {
                    jobs.save(SnippetJob(SnippetJobId(snippetId, kind), JobStatus.QUEUED, 0, null, clock.instant()))
                } else {
                    job.status = JobStatus.QUEUED
                    job.attempts = 0
                    job.startedAt = null
                    job.updatedAt = clock.instant()
                }
            }
        }
    }

    /**
     * Vuelve a poner en la cola un trabajo que quedó a medias, **sin tocar los intentos**.
     *
     * Es lo que usa el barrido, y por eso no es `enqueue`: encolar de nuevo reinicia los intentos
     * porque un cambio del usuario trae datos nuevos, pero un reintento del barrido es el mismo
     * trabajo otra vez. Con el reinicio, `max-attempts` nunca se alcanzaba y un snippet que falla
     * siempre se reintentaba cada lease para siempre.
     *
     * Devuelve si hay que publicar el mensaje: false si el trabajo ya no existe, ya se hizo, o se
     * agotó acá mismo. Lo último pasa cuando el consumidor se muere siempre antes de poder contar su
     * intento: sin este chequeo, nadie lo daría por perdido nunca.
     */
    fun requeue(
        snippetId: UUID,
        kind: JobKind,
    ): Boolean {
        val agotado =
            transactions.execute {
                val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null) ?: return@execute null
                if (!job.status.pendiente) return@execute null

                if (job.attempts >= maxAttempts) {
                    job.status = JobStatus.FAILED
                    job.startedAt = null
                    job.updatedAt = clock.instant()
                    return@execute true
                }

                job.status = JobStatus.QUEUED
                job.startedAt = null
                job.updatedAt = clock.instant()
                false
            }

        // null: no hay trabajo que reencolar. true: se agotó acá mismo, y hay que avisarlo
        if (agotado == null) return false
        if (agotado) return seRindio(snippetId, kind)
        return true
    }

    /**
     * Pasa el trabajo a RUNNING y cuenta el intento. False si no hay trabajo que hacer.
     *
     * **Solo toma lo que está en la cola.** Los dos caminos legítimos para que haya trabajo —`enqueue`
     * desde el pedido del usuario y `requeue` desde el barrido— dejan la fila en QUEUED, así que una
     * orden repetida no hace nada: dos cambios de reglas seguidos, o el barrido republicando algo que
     * el expansor ya publicó, no vuelven a correr un trabajo terminado. Sin esto no daba un resultado
     * mal, pero eran llamadas de más a PrintScript, que es justo lo que la teórica cuida con el pacing.
     */
    fun take(
        snippetId: UUID,
        kind: JobKind,
    ): Boolean =
        transactions.execute {
            val job = jobs.findById(SnippetJobId(snippetId, kind)).orElse(null) ?: return@execute false
            if (job.status != JobStatus.QUEUED) {
                log.info("No se hizo el trabajo {} del snippet {}: está en {}", kind, snippetId, job.status)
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
            log.warn("No se pudo hacer el trabajo {} del snippet {}: {}", kind, snippetId, motivo)
            seRindio(snippetId, kind)
        } else {
            log.info("Quedó para reintentar el trabajo {} del snippet {}: {}", kind, snippetId, motivo)
        }
    }

    /**
     * El trabajo se dio por perdido: queda en el log y se avisa.
     *
     * El aviso va **después** de que la transacción cerró, no adentro: lo que haga el que escucha es
     * otra escritura, y si fallara no tiene que arrastrarse el FAILED del trabajo.
     *
     * Devuelve false para que `requeue` lo use directo: un trabajo agotado no se publica.
     */
    private fun seRindio(
        snippetId: UUID,
        kind: JobKind,
    ): Boolean {
        log.warn("Se agotaron los {} intentos del trabajo {} del snippet {}", maxAttempts, kind, snippetId)
        // A todos, y cada uno filtra por su kind: sumar un tipo de trabajo no toca el ledger, y con un
        // solo JobGaveUp inyectado el segundo bean del tipo ya no dejaria arrancar a Spring
        gaveUp.forEach { it.gaveUp(snippetId, kind) }
        return false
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
