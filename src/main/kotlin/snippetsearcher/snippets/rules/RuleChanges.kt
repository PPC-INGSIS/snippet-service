package snippetsearcher.snippets.rules

import snippetsearcher.snippets.language.RuleKind

/**
 * Avisar que un usuario cambió sus reglas.
 *
 * Un puerto para que `RuleService` no sepa de colas: guardar reglas tiene consecuencias en segundo
 * plano —hoy volver a lintear, con #37 también formatear— y con qué se transportan no es asunto suyo.
 *
 * Avisa **qué pasó**, no qué hacer: es el evento, y por eso recibe el `RuleKind` y no una orden. Quien
 * reaccione se suscribe sin que esto cambie.
 */
fun interface RuleChanges {
    fun changed(
        ownerId: String,
        kind: RuleKind,
    )
}
