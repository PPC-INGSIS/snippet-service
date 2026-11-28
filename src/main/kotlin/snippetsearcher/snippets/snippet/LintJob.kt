package snippetsearcher.snippets.snippet

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import snippetsearcher.snippets.jobs.JobKind
import snippetsearcher.snippets.jobs.JobLedger
import java.util.UUID

/**
 * Vuelve a lintear un snippet y guarda si cumple las reglas de su dueño (US 15).
 *
 * Es el trabajo en sí, sin Redis: lo llama el consumidor y así se prueba sin cola.
 *
 * **Un snippet que no cumple no es un trabajo que falla.** `NOT_COMPLIANT` y `FAILED` son resultados:
 * el linteo se hizo y la respuesta es que el snippet rompe una regla, o que el lenguaje no puede
 * lintearlo así como está. Ninguno de los dos se arregla reintentando. Lo que sí se reintenta es que
 * PrintScript no haya contestado, que deja al snippet en `PENDING` sin resultado.
 *
 * Es la misma distinción que en los tests (#38), y es la que evita que un snippet que siempre rompe
 * una regla se relintee para siempre.
 */
@Service
class LintJob(
    private val repository: SnippetRepository,
    private val access: SnippetContent,
    private val linter: SnippetLinter,
    private val ledger: JobLedger,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Lintea el snippet.
     *
     * No lanza nada: lo llama un consumidor de Redis, y una excepción que se escape de ahí **corta la
     * suscripción** y el consumidor deja de procesar todo lo demás.
     */
    fun run(snippetId: UUID) {
        val snippet = repository.findById(snippetId).orElse(null)
        if (snippet == null) {
            // Se borró entre el cambio de reglas y el mensaje. La fila del trabajo se fue con él por la FK
            log.info("No se linteó el snippet {}: ya no existe", snippetId)
            return
        }

        if (!ledger.take(snippetId, JobKind.LINT)) return

        when (val content = access.contentOf(snippetId)) {
            is SnippetContentResult.Found ->
                if (linter.lint(snippet, content.content) == LintStatus.PENDING) {
                    // Quedó pendiente: no hubo resultado, así que hay que volver a intentarlo
                    ledger.retryLater(snippetId, JobKind.LINT, "no se pudo lintear")
                } else {
                    ledger.finish(snippetId, JobKind.LINT)
                }

            SnippetContentResult.Missing -> ledger.retryLater(snippetId, JobKind.LINT, "falta el contenido")
            is SnippetContentResult.Unavailable ->
                ledger.retryLater(snippetId, JobKind.LINT, content.message)
        }
    }
}

/**
 * El contenido de un snippet, sin chequear accesos.
 *
 * El trabajo corre sin usuario y sobre un snippet que ya sabe de quién es, así que no hay acceso que
 * verificar: pedirlo por `SnippetService.find` obligaría a inventar un usuario para una regla que acá
 * no aplica.
 */
fun interface SnippetContent {
    fun contentOf(snippetId: UUID): SnippetContentResult
}

sealed interface SnippetContentResult {
    data class Found(
        val content: String,
    ) : SnippetContentResult

    /** El asset service contestó bien y no tiene el contenido: son nuestros datos los inconsistentes. */
    data object Missing : SnippetContentResult

    /** El asset service no contestó: reintentar sirve. */
    data class Unavailable(
        val message: String,
    ) : SnippetContentResult
}
