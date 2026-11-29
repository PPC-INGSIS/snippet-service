package snippetsearcher.snippets.snippet

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

/**
 * Lo que responde un pedido de leer un snippet, sea cual sea la versión que se pide.
 *
 * Leer falla igual para el `GET` del snippet y para la descarga del original: no existe o no tenés
 * acceso, Permisos no contestó, o falta el contenido. Lo único que cambia es qué se devuelve si se
 * encontró, y eso lo pasa cada endpoint en `found`.
 */
internal fun FindSnippetResult.toResponse(
    found: (FindSnippetResult.Found) -> ResponseEntity<out Any>,
): ResponseEntity<out Any> =
    when (this) {
        is FindSnippetResult.Found -> found(this)

        FindSnippetResult.NotFound -> ResponseEntity.notFound().build()

        // 502: el snippet existe pero Permisos no contestó, así que no se sabe si se puede leer
        is FindSnippetResult.AccessUnknown ->
            ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(UpstreamErrorResponse("No se pudo verificar el acceso al snippet"))

        // 500 y no 502: el asset service contestó bien, lo inconsistente son nuestros datos (ya quedó en el log)
        FindSnippetResult.ContentMissing -> ResponseEntity.internalServerError().build()

        // 502 y no 404: el snippet existe, falló el servicio que guarda su contenido
        is FindSnippetResult.ContentUnavailable ->
            ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(UpstreamErrorResponse("No se pudo leer el contenido del snippet"))
    }
