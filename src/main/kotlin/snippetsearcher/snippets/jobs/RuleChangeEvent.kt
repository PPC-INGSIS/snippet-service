package snippetsearcher.snippets.jobs

import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper

/**
 * El mensaje que se publica cuando un usuario cambia sus reglas.
 *
 * Es un **evento** y no una orden: dice qué pasó ("este usuario cambió sus reglas de linteo"), no qué
 * hacer. Quien quiera reaccionar se suscribe —hoy el expansor, mañana una métrica o una notificación—
 * sin que el que publica tenga que conocerlo. Es el Open/Closed con el que la teórica motiva el patrón
 * (diap. 21-23).
 *
 * Y es **uno solo por cambio**, no uno por snippet: el pedido del usuario publica un `XADD` en vez de
 * N, y el fan-out queda en segundo plano.
 *
 * **Quien quiera reaccionar necesita su propio grupo de consumidores.** En un grupo de Redis cada
 * mensaje le llega a uno solo, así que un consumidor nuevo en el mismo grupo que el expansor no suma
 * una reacción: se roban los eventos entre sí. Con su propio grupo, los dos reciben todos. Es el mismo
 * problema que nos rompió tests, y es la condición para que "sumar una reacción sin tocar nada" sea
 * cierto.
 */
data class RuleChangeEvent(
    val ownerId: String,
    val kind: JobKind,
)

/**
 * Serializa y lee el evento.
 *
 * Aparte del productor y del consumidor para que ninguno de los dos sepa de JSON, y para que el
 * formato del mensaje —lo único que los acopla— esté escrito en un solo lugar.
 */
@Component
class RuleChangeEvents(
    private val json: ObjectMapper,
) {
    fun write(event: RuleChangeEvent): String = json.writeValueAsString(event)

    /** El evento, o null si el mensaje no se puede leer: un mensaje roto no es un trabajo. */
    fun read(payload: String): RuleChangeEvent? =
        try {
            json.readValue(payload, RuleChangeEvent::class.java)
        } catch (ignored: JacksonException) {
            null
        }
}
