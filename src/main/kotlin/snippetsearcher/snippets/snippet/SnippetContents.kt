package snippetsearcher.snippets.snippet

import org.springframework.stereotype.Component
import snippetsearcher.snippets.asset.AssetClient
import snippetsearcher.snippets.asset.ContentResult
import java.util.UUID

/**
 * El contenido de un snippet, tal como lo tiene el asset service.
 *
 * Traduce los resultados del cliente a los dos casos que le importan a un trabajo en segundo plano:
 * "no está" no se arregla reintentando y "no contestó" sí.
 */
@Component
class SnippetContents(
    private val assetClient: AssetClient,
) : SnippetContent {
    override fun contentOf(snippetId: UUID): SnippetContentResult =
        when (val result = assetClient.get(snippetId)) {
            is ContentResult.Found -> SnippetContentResult.Found(result.content)
            ContentResult.NotFound -> SnippetContentResult.Missing
            is ContentResult.Failed -> SnippetContentResult.Unavailable(result.message)
        }
}
