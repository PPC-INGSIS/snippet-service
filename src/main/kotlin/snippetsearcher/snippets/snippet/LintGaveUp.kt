package snippetsearcher.snippets.snippet

import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import snippetsearcher.snippets.jobs.JobGaveUp
import snippetsearcher.snippets.jobs.JobKind
import java.util.UUID

/**
 * Cuando el linteo de un snippet se da por perdido, el snippet queda en FAILED.
 *
 * Es lo único que ve el usuario: la tabla de trabajos es interna, y sin esto un snippet cuyo linteo se
 * agotó se queda mostrando `pending` para siempre, como si todavía fuera a pasar algo.
 *
 * `FAILED` ya existe y significa exactamente esto —"no se pudo lintear y no se va a reintentar"— así
 * que no hace falta un estado nuevo ni que la UI cambie.
 */
@Component
class LintGaveUp(
    private val repository: SnippetRepository,
) : JobGaveUp {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun gaveUp(
        snippetId: UUID,
        kind: JobKind,
    ) {
        // Los otros tipos no tienen nada que avisar: para los tests, el `pending` del listado sale del
        // estado del trabajo, así que un trabajo agotado ya se ve como "no pendiente"
        if (kind != JobKind.LINT) return

        try {
            repository.updateLintStatus(snippetId, LintStatus.FAILED)
        } catch (failure: DataAccessException) {
            log.warn("No se pudo marcar FAILED el linteo del snippet {}", snippetId, failure)
        } catch (failure: TransactionException) {
            log.warn("No se pudo marcar FAILED el linteo del snippet {}", snippetId, failure)
        }
    }
}
