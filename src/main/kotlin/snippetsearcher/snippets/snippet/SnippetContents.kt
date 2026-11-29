package snippetsearcher.snippets.snippet

import org.springframework.stereotype.Component
import snippetsearcher.snippets.asset.AssetClient
import snippetsearcher.snippets.asset.ContentKind
import snippetsearcher.snippets.asset.ContentResult
import snippetsearcher.snippets.asset.DeleteContentResult
import java.util.UUID

/**
 * El contenido de un snippet sobre el asset service, en sus dos versiones.
 *
 * **La regla de qué ve el usuario está acá y en ningún otro lado**: el formateado si existe, y si no el
 * original. Es lo que hace visible el formateo automático (US 12), y es lo que leen el `GET`, la
 * ejecución, los tests y el linteo, así que lo que el usuario ve y lo que el sistema evalúa coinciden.
 *
 * El original nunca se toca: queda bajo su clave para la descarga de la US 13.
 */
@Component
class SnippetContents(
    private val assetClient: AssetClient,
) : SnippetContent {
    override fun contentOf(snippetId: UUID): SnippetContentResult =
        when (val formateado = assetClient.get(snippetId, ContentKind.FORMATTED)) {
            is ContentResult.Found -> SnippetContentResult.Found(formateado.content)
            // Falta o no se pudo leer: una copia derivada no tiene que impedir ver el snippet
            else -> originalOf(snippetId)
        }

    override fun originalOf(snippetId: UUID): SnippetContentResult = traducir(assetClient.get(snippetId))

    override fun deleteBoth(snippetId: UUID): Boolean {
        val original = assetClient.delete(snippetId)
        val formateado = assetClient.delete(snippetId, ContentKind.FORMATTED)
        return original is DeleteContentResult.Deleted && formateado is DeleteContentResult.Deleted
    }

    override fun discardFormatted(snippetId: UUID): Boolean =
        assetClient.delete(snippetId, ContentKind.FORMATTED) is DeleteContentResult.Deleted

    private fun traducir(result: ContentResult): SnippetContentResult =
        when (result) {
            is ContentResult.Found -> SnippetContentResult.Found(result.content)
            ContentResult.NotFound -> SnippetContentResult.Missing
            is ContentResult.Failed -> SnippetContentResult.Unavailable(result.message)
        }
}
