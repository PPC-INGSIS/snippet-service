package snippetsearcher.snippets.asset

import java.util.UUID

/**
 * Lo que Snippets necesita del asset service: guardar, leer y borrar el contenido de un snippet.
 *
 * El contenido no vive en Postgres. La base guarda los datos (nombre, lenguaje, versión)
 * y el archivo vive acá, porque un snippet puede tener diez líneas o diez mil.
 */
interface AssetClient {
    fun put(
        snippetId: UUID,
        content: String,
        kind: ContentKind = ContentKind.ORIGINAL,
    ): SaveContentResult

    fun get(
        snippetId: UUID,
        kind: ContentKind = ContentKind.ORIGINAL,
    ): ContentResult

    fun delete(
        snippetId: UUID,
        kind: ContentKind = ContentKind.ORIGINAL,
    ): DeleteContentResult
}

/**
 * Las dos versiones del contenido de un snippet.
 *
 * El formateado se guarda **con otra clave en el mismo container** y no en un container aparte: un
 * container nuevo dependería de que el asset service de la cátedra lo cree solo, y eso no se puede
 * verificar sin desplegarlo. Una clave derivada funciona con cualquier almacenamiento de clave-valor.
 */
enum class ContentKind {
    /** Lo que el usuario guardó. Lo escribe el PUT y es el que nunca se pierde (US 13). */
    ORIGINAL,

    /** Derivado: el original con las reglas de formateo activas del dueño (US 12). */
    FORMATTED,
    ;

    fun keyOf(snippetId: UUID): String =
        when (this) {
            ORIGINAL -> snippetId.toString()
            FORMATTED -> "$snippetId-formatted"
        }
}

sealed interface DeleteContentResult {
    /** El contenido ya no está: se borró, o no estaba. Para quien llama es lo mismo. */
    data object Deleted : DeleteContentResult

    /** No se pudo borrar: el servicio falló o no contestó. */
    data class Failed(
        val message: String,
    ) : DeleteContentResult
}

sealed interface SaveContentResult {
    data object Saved : SaveContentResult

    /** No se pudo guardar: el servicio falló o no contestó. */
    data class Failed(
        val message: String,
    ) : SaveContentResult
}

sealed interface ContentResult {
    data class Found(
        val content: String,
    ) : ContentResult

    /** No hay contenido para ese snippet. */
    data object NotFound : ContentResult

    /** No se pudo saber: el servicio falló o no contestó. Distinto de "no está". */
    data class Failed(
        val message: String,
    ) : ContentResult
}
