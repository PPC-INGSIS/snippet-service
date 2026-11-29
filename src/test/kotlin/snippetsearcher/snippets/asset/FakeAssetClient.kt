package snippetsearcher.snippets.asset

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Reemplazo del asset service para los tests: guarda en memoria.
 *
 * Con `failWith` se le pide que falle, para probar qué pasa cuando el servicio no responde.
 */
class FakeAssetClient : AssetClient {
    // Por snippet y por version: si las dos compartieran clave, guardar el formateado pisaria el
    // original, que es justo lo que no tiene que pasar (US 13)
    private val contents = ConcurrentHashMap<Pair<UUID, ContentKind>, String>()

    /** Si no es null, put(), get() y delete() fallan con este mensaje en vez de actuar. */
    var failWith: String? = null

    /** Si no es null, solo delete() falla: guarda bien y no puede borrar, para probar una limpieza que falla. */
    var failDeletesWith: String? = null

    /** Cuántas veces se pidió un contenido, para probar quién llama al asset service y quién no. */
    var gets = 0
        private set

    override fun put(
        snippetId: UUID,
        content: String,
        kind: ContentKind,
    ): SaveContentResult {
        failWith?.let { return SaveContentResult.Failed(it) }

        contents[snippetId to kind] = content
        return SaveContentResult.Saved
    }

    override fun get(
        snippetId: UUID,
        kind: ContentKind,
    ): ContentResult {
        gets++
        failWith?.let { return ContentResult.Failed(it) }

        return contents[snippetId to kind]?.let { ContentResult.Found(it) } ?: ContentResult.NotFound
    }

    override fun delete(
        snippetId: UUID,
        kind: ContentKind,
    ): DeleteContentResult {
        (failWith ?: failDeletesWith)?.let { return DeleteContentResult.Failed(it) }

        contents.remove(snippetId to kind)
        return DeleteContentResult.Deleted
    }

    /** El contenido formateado que se guardo, o null. Para probar que el trabajo de formateo lo dejo. */
    fun formatted(snippetId: UUID): String? = contents[snippetId to ContentKind.FORMATTED]

    fun clear() {
        contents.clear()
        failWith = null
        failDeletesWith = null
        gets = 0
    }

    fun count() = contents.size
}

@TestConfiguration(proxyBeanMethods = false)
class FakeAssetConfiguration {
    @Bean
    @Primary
    fun fakeAssetClient() = FakeAssetClient()
}
