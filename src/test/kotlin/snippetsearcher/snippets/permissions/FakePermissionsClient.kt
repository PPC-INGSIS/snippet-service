package snippetsearcher.snippets.permissions

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.security.core.context.SecurityContextHolder
import snippetsearcher.snippets.security.UserAccessToken
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Reemplazo de Permisos para los tests: guarda los accesos en memoria.
 *
 * Con `failWith` se le pide que falle, para probar qué pasa cuando Permisos no responde.
 */
class FakePermissionsClient : PermissionsClient {
    // snippetId -> (userId -> rol)
    private val accesos = ConcurrentHashMap<UUID, MutableMap<String, String>>()

    /** Si no es null, todos los métodos fallan con este mensaje en vez de actuar. */
    var failWith: String? = null

    override fun registerOwner(
        snippetId: UUID,
        ownerId: String,
    ): RegisterAccessResult = registrar(snippetId, ownerId, "OWNER")

    override fun registerReader(
        snippetId: UUID,
        userId: String,
    ): RegisterAccessResult = registrar(snippetId, userId, "READ")

    private fun registrar(
        snippetId: UUID,
        userId: String,
        rol: String,
    ): RegisterAccessResult {
        failWith?.let { return RegisterAccessResult.Failed(it) }

        // Igual que Permisos: la clave es (snippet, usuario) y, si ya existe, responde 409 y no toca
        // el rol. Por eso putIfAbsent: si el dueño comparte consigo mismo, sigue siendo OWNER
        accesos.computeIfAbsent(snippetId) { ConcurrentHashMap() }.putIfAbsent(userId, rol)
        return RegisterAccessResult.Registered
    }

    override fun deleteAccesses(snippetId: UUID): DeleteAccessesResult {
        failWith?.let { return DeleteAccessesResult.Failed(it) }

        accesos.remove(snippetId)
        return DeleteAccessesResult.Deleted
    }

    // El token que tendría que viajar a Permisos en la última consulta de rol: el del usuario del hilo
    var lastRoleToken: String? = null

    // Y los permisos de la autenticación del hilo en ese momento: los scopes, como en un pedido HTTP
    var lastRoleAuthorities: Set<String> = emptySet()

    override fun roleOf(
        snippetId: UUID,
        userId: String,
    ): RoleResult {
        // Lo mismo que leería HttpPermissionsClient: sin usuario en el hilo, el de verdad no tiene qué mandar
        lastRoleToken = UserAccessToken().currentOrNull()
        lastRoleAuthorities =
            SecurityContextHolder
                .getContext()
                .authentication
                ?.authorities
                ?.mapNotNull { it.authority }
                ?.toSet()
                .orEmpty()
        failWith?.let { return RoleResult.Failed(it) }

        return accesos[snippetId]?.get(userId)?.let { RoleResult.Found(it) } ?: RoleResult.None
    }

    override fun sharedWith(userId: String): SharedSnippetsResult {
        failWith?.let { return SharedSnippetsResult.Failed(it) }

        return SharedSnippetsResult.Found(accesos.filterValues { it[userId] == "READ" }.keys.toList())
    }

    fun ownerOf(snippetId: UUID): String? = accesos[snippetId]?.entries?.firstOrNull { it.value == "OWNER" }?.key

    fun rolDe(
        snippetId: UUID,
        userId: String,
    ): String? = accesos[snippetId]?.get(userId)

    fun accesosDe(snippetId: UUID): Int = accesos[snippetId]?.size ?: 0

    fun count() = accesos.size

    fun clear() {
        accesos.clear()
        failWith = null
        lastRoleToken = null
        lastRoleAuthorities = emptySet()
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakePermissionsConfiguration {
    @Bean
    @Primary
    fun fakePermissionsClient() = FakePermissionsClient()
}
