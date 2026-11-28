package snippetsearcher.snippets.snippet

/**
 * Volver a lintear todos los snippets de un usuario, en segundo plano (US 15).
 *
 * Un puerto para que `RuleService` no sepa de colas ni de snippets: cambiar una regla de linteo deja
 * trabajo pendiente, y con qué se transporta no es asunto suyo. Así sus tests no necesitan un Redis.
 */
fun interface RelintQueue {
    /** Marca los snippets del usuario como pendientes y encola el linteo de cada uno. */
    fun relintAll(ownerId: String)
}
