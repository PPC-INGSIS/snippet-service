package snippetsearcher.snippets.jobs

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/**
 * Un trabajo en segundo plano sobre un snippet: en qué estado está y cuántas veces se intentó.
 *
 * Es la tabla de tareas de la teórica (enfoques #4 y #5) y **la fuente de verdad**: la librería de la
 * cátedra confirma cada mensaje al entregarlo (`receiveAutoAck`), así que un consumidor que se cae no
 * lo recupera. Lo que quedó sin hacer se sabe mirando esta tabla, no preguntándole a Redis.
 *
 * El tipo es parte de la clave: correr los tests y volver a lintear son trabajos distintos sobre el
 * mismo snippet y avanzan por su cuenta.
 */
@Entity
@Table(name = "snippet_job")
class SnippetJob(
    @EmbeddedId
    val id: SnippetJobId,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: JobStatus,
    @Column(nullable = false)
    var attempts: Int,
    // Cuándo lo tomó un consumidor: null mientras está encolado
    @Column(name = "started_at")
    var startedAt: Instant?,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
)

@Embeddable
data class SnippetJobId(
    @Column(name = "snippet_id", nullable = false)
    val snippetId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val kind: JobKind,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

enum class JobKind {
    /** Correr los tests del snippet (#38). */
    TESTS,

    /** Volver a lintearlo con las reglas de su dueño (#36). */
    LINT,

    /** Formatearlo con las reglas de su dueño (#37). */
    FORMAT,
}

enum class JobStatus {
    /** Encolado: hay un mensaje, nadie lo tomó todavía. */
    QUEUED,

    /** Un consumidor lo está haciendo. Con `startedAt` viejo, es uno que se murió. */
    RUNNING,

    /** Hecho. */
    FINISHED,

    /** Se agotaron los intentos. No se reintenta más: un snippet roto no puede tapar a los demás. */
    FAILED,
    ;

    /** Si lo que se puede leer hoy del snippet puede quedar viejo en cualquier momento. */
    val pendiente: Boolean get() = this == QUEUED || this == RUNNING
}

interface SnippetJobRepository : JpaRepository<SnippetJob, SnippetJobId> {
    /**
     * Los trabajos que quedaron a medias: encolados sin que nadie los tome, o corriendo desde hace
     * demasiado, que es un consumidor que se murió y no uno trabajando.
     *
     * `updatedAt` y no `startedAt` para los QUEUED, porque un encolado todavía no tiene lease: lo que
     * se mide ahí es cuánto hace que está esperando.
     */
    @Query(
        """
        SELECT j FROM SnippetJob j
        WHERE (j.status = snippetsearcher.snippets.jobs.JobStatus.QUEUED AND j.updatedAt < :limite)
           OR (j.status = snippetsearcher.snippets.jobs.JobStatus.RUNNING AND j.startedAt < :limite)
        """,
    )
    fun aMedias(limite: Instant): List<SnippetJob>
}
