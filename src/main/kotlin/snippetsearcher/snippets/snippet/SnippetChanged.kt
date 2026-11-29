package snippetsearcher.snippets.snippet

import java.util.UUID

/**
 * Avisar que un snippet cambió.
 *
 * Un puerto para que `SnippetService` no enumere qué hay que rehacer: hoy correr sus tests (US 16) y
 * rehacer su copia formateada (US 12), mañana lo que se sume. Avisa **qué pasó**, no qué hacer, igual
 * que `RuleChanges` con las reglas.
 */
fun interface SnippetChanged {
    fun changed(snippetId: UUID)
}
