package snippetsearcher.snippets.jobs

import java.util.UUID

/**
 * Publica la orden de hacer un trabajo de un tipo sobre un snippet.
 *
 * Lo implementa el productor de cada tipo, y quien necesita publicar —el expansor de un cambio de
 * reglas, el barrido— inyecta la **lista** y la indexa por `kind`. Así ninguno de los dos enumera los
 * tipos: sumar uno es un productor más y nada que tocar, igual que con `JobGaveUp`.
 *
 * Solo publica: la fila del trabajo la escribió antes quien lo encoló, y es esa fila la que decide si
 * hay trabajo que hacer.
 */
interface JobOrders {
    val kind: JobKind

    fun publish(snippetId: UUID)
}
