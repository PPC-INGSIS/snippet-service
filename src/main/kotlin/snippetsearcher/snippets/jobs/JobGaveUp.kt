package snippetsearcher.snippets.jobs

import java.util.UUID

/**
 * Qué más pasa cuando un trabajo se da por perdido, además de quedar FAILED en la tabla.
 *
 * Existe porque la tabla de trabajos no es lo que ve el usuario: si el linteo de un snippet se agota,
 * su `lint_status` tiene que decirlo, o el snippet se queda en `pending` para siempre y nadie se
 * entera de que el sistema dejó de intentar. Es el *"the user may never know"* que la teórica marca
 * como el costo del procesamiento en segundo plano (diap. 20).
 *
 * Un puerto y no un `when` en el ledger porque qué significa "me rindo" es del dominio de cada tipo de
 * trabajo, y el ledger no sabe de linteo ni de tests.
 */
fun interface JobGaveUp {
    fun gaveUp(
        snippetId: UUID,
        kind: JobKind,
    )
}
