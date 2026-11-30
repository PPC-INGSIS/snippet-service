package snippetsearcher.snippets.formatting

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import snippetsearcher.snippets.asset.AssetClient
import snippetsearcher.snippets.asset.ContentKind
import snippetsearcher.snippets.asset.SaveContentResult
import snippetsearcher.snippets.jobs.JobKind
import snippetsearcher.snippets.jobs.JobLedger
import snippetsearcher.snippets.jobs.LintProducer
import snippetsearcher.snippets.snippet.SnippetContent
import snippetsearcher.snippets.snippet.SnippetContentResult
import snippetsearcher.snippets.snippet.SnippetRepository
import java.util.UUID

/**
 * Formatea un snippet con las reglas de su dueño y guarda el resultado aparte (US 12).
 *
 * **Formatea el original, no lo que ve el usuario.** Es lo único del servicio que lee la versión
 * original a propósito: formatear la salida del formateo sería formatear dos veces, y si las reglas
 * cambiaron, sobre una base que ya no corresponde.
 *
 * **El original no se toca.** La versión formateada va a su propia clave, así que la descarga original
 * de la US 13 siempre tiene qué devolver. Lo que cambia es qué se lee por defecto: `SnippetContents`
 * devuelve la formateada si existe, y por eso el usuario ve sus snippets formateados sin que nadie le
 * haya pisado lo que escribió.
 *
 * **Un código que no se puede formatear es un resultado, no un trabajo que falla.** Si el lenguaje lo
 * rechaza, reintentarlo da lo mismo: el trabajo termina y la copia formateada simplemente no existe,
 * así que se sigue leyendo el original. Lo que sí se reintenta es que PrintScript no haya contestado.
 *
 * **Guardar la copia formateada encola un re-linteo.** Cambió lo que se lee, y el estado de linteo era
 * del original: sin esto quedaría el de un contenido que el usuario ya no ve.
 */
@Service
class FormatJob(
    private val repository: SnippetRepository,
    private val contents: SnippetContent,
    private val formatter: SnippetFormatService,
    private val assetClient: AssetClient,
    private val ledger: JobLedger,
    private val lints: LintProducer,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Formatea el snippet.
     *
     * No lanza nada: lo llama un consumidor de Redis, y una excepción que se escape de ahí **corta la
     * suscripción** y el consumidor deja de procesar todo lo demás.
     */
    fun run(snippetId: UUID) {
        val snippet = repository.findById(snippetId).orElse(null)
        if (snippet == null) {
            // Se borró entre el cambio de reglas y el mensaje. La fila del trabajo se fue por la FK
            log.info("No se formateó el snippet {}: ya no existe", snippetId)
            return
        }

        if (!ledger.take(snippetId, JobKind.FORMAT)) return

        when (val original = contents.originalOf(snippetId)) {
            is SnippetContentResult.Found -> formatear(snippetId, snippet.ownerId, original.content)
            SnippetContentResult.Missing -> ledger.retryLater(snippetId, JobKind.FORMAT, "falta el contenido")
            is SnippetContentResult.Unavailable ->
                ledger.retryLater(snippetId, JobKind.FORMAT, original.message)
        }
    }

    private fun formatear(
        snippetId: UUID,
        ownerId: String,
        original: String,
    ) {
        when (val formatted = formatter.format(ownerId, snippetId, original)) {
            is FormatSnippetResult.Formatted -> guardar(snippetId, formatted.content)

            // El lenguaje no puede formatearlo así como está: reintentar da lo mismo. Sin copia
            // formateada se sigue leyendo el original, que es lo que el usuario escribió
            is FormatSnippetResult.Rejected -> {
                log.info("No se formateó el snippet {}: {}", snippetId, formatted.message)
                ledger.finish(snippetId, JobKind.FORMAT)
            }

            // Datos nuestros inconsistentes, no una caída: tampoco se arregla reintentando
            FormatSnippetResult.LanguageMissing -> ledger.finish(snippetId, JobKind.FORMAT)

            FormatSnippetResult.NotFound ->
                ledger.retryLater(snippetId, JobKind.FORMAT, "el snippet dejó de estar accesible")

            is FormatSnippetResult.Unavailable ->
                ledger.retryLater(snippetId, JobKind.FORMAT, formatted.message)
        }
    }

    private fun guardar(
        snippetId: UUID,
        content: String,
    ) {
        when (val saved = assetClient.put(snippetId, content, ContentKind.FORMATTED)) {
            is SaveContentResult.Saved ->
                // El formateo no está terminado hasta que quedó asentado el re-linteo
                if (lints.enqueue(snippetId)) {
                    ledger.finish(snippetId, JobKind.FORMAT)
                } else {
                    ledger.retryLater(snippetId, JobKind.FORMAT, "no se pudo encolar el linteo")
                }
            // Se formateó pero no se pudo guardar: el trabajo no está hecho
            is SaveContentResult.Failed -> ledger.retryLater(snippetId, JobKind.FORMAT, saved.message)
        }
    }
}
