package snippetsearcher.snippets.snippet

import java.util.UUID

/**
 * Avisar que un snippet se creó o cambió.
 *
 * Un puerto para que `SnippetService` no enumere qué hay que hacer: hoy correr sus tests (US 16) y
 * rehacer su copia formateada (US 12), mañana lo que se sume. Avisa **qué pasó**, no qué hacer, igual
 * que `RuleChanges` con las reglas.
 *
 * Crear y cambiar son dos avisos y no uno porque no disparan lo mismo: un snippet recién creado no
 * tiene tests que correr, pero sí hay que formatearlo. Con un solo aviso, el que lo implementa no
 * podría distinguirlos, o encolaría trabajos que no hacen nada.
 */
interface SnippetChanged {
    fun created(snippetId: UUID)

    fun changed(snippetId: UUID)
}
