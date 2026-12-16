package snippetsearcher.snippets.jobs

import org.springframework.stereotype.Component
import snippetsearcher.snippets.snippet.SnippetChanged
import java.util.UUID

/**
 * Lo que hay que hacer cuando un snippet se crea o cambia: formatearlo (US 12) y, si cambió, correr
 * sus tests (US 16).
 *
 * Que la lista viva acá y no en `SnippetService` es lo que deja sumar un trabajo sin tocar el servicio
 * de snippets, que no tiene por qué saber qué se dispara al guardar.
 *
 * Encola de a uno y no por lote porque es un solo snippet: el que el usuario acaba de guardar.
 */
@Component
class SnippetChangedJobs(
    private val tests: TestRunProducer,
    private val formats: FormatProducer,
    private val lints: LintProducer,
) : SnippetChanged {
    // Recién creado no tiene tests: encolarlos sería un trabajo que corre cero casos
    override fun created(snippetId: UUID) {
        formats.enqueue(snippetId)
        lints.enqueue(snippetId)
    }

    override fun changed(snippetId: UUID) {
        tests.enqueue(snippetId)
        formats.enqueue(snippetId)
        lints.enqueue(snippetId)
    }
}
