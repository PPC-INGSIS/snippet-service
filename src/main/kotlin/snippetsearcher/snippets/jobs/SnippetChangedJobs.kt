package snippetsearcher.snippets.jobs

import org.springframework.stereotype.Component
import snippetsearcher.snippets.snippet.SnippetChanged
import java.util.UUID

/**
 * Lo que hay que rehacer cuando un snippet cambia: correr sus tests (US 16) y rehacer su copia
 * formateada (US 12).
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
) : SnippetChanged {
    override fun changed(snippetId: UUID) {
        tests.enqueue(snippetId)
        formats.enqueue(snippetId)
    }
}
