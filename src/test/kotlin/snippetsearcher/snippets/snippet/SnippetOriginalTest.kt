package snippetsearcher.snippets.snippet

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.asset.ContentKind
import snippetsearcher.snippets.asset.FakeAssetClient
import snippetsearcher.snippets.asset.FakeAssetConfiguration
import snippetsearcher.snippets.permissions.FakePermissionsClient
import snippetsearcher.snippets.permissions.FakePermissionsConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration
import java.util.UUID

/**
 * Bajar lo que el usuario escribió, sin formatear (US 13).
 *
 * Lo que importa es que sea **otra cosa que el `GET` normal** cuando hay copia formateada, y lo mismo
 * cuando no la hay. El acceso y los errores son los del `GET`: comparten el código, y acá se prueba que
 * esta ruta también los respeta.
 *
 * En un archivo aparte de `SnippetControllerTest` por tamaño, con la misma configuración: Spring
 * reutiliza el contexto y no levanta otro.
 */
@Import(
    TestcontainersConfiguration::class,
    FakePrintScriptConfiguration::class,
    FakeAssetConfiguration::class,
    FakePermissionsConfiguration::class,
)
@SpringBootTest
@AutoConfigureMockMvc
class SnippetOriginalTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val repository: SnippetRepository,
    @Autowired private val asset: FakeAssetClient,
    @Autowired private val permissions: FakePermissionsClient,
) {
    @BeforeEach
    fun limpiar() {
        asset.clear()
        permissions.clear()
    }

    @Test
    fun `GET original devuelve lo que escribio el usuario aunque haya copia formateada`() {
        val id = guardado("auth0|ana")
        asset.put(id, FORMATEADO, ContentKind.FORMATTED)

        original(id, "auth0|ana").andExpect {
            status { isOk() }
            jsonPath("$.content") { value(ORIGINAL) }
        }
        // Y el GET normal sigue mostrando el formateado: son dos versiones distintas
        leer(id, "auth0|ana").andExpect { jsonPath("$.content") { value(FORMATEADO) } }
    }

    // Sin copia formateada, lo que se ve es lo que se escribió: las dos rutas coinciden
    @Test
    fun `GET original de un snippet sin formatear devuelve lo mismo que el GET`() {
        val id = guardado("auth0|ana")

        original(id, "auth0|ana").andExpect {
            status { isOk() }
            jsonPath("$.content") { value(ORIGINAL) }
        }
        leer(id, "auth0|ana").andExpect { jsonPath("$.content") { value(ORIGINAL) } }
    }

    @Test
    fun `GET original de un snippet compartido responde 200`() {
        val id = guardado("auth0|ana")
        permissions.registerReader(id, "auth0|beto")

        original(id, "auth0|beto").andExpect {
            status { isOk() }
            jsonPath("$.content") { value(ORIGINAL) }
        }
    }

    // 404 y no 403, como en el GET: un 403 le confirmaría a cualquiera que ese id existe
    @Test
    fun `GET original de un snippet de otro usuario responde 404`() {
        val id = guardado("auth0|ana")

        original(id, "auth0|intruso").andExpect { status { isNotFound() } }
    }

    @Test
    fun `GET original con el asset service caido responde 502`() {
        val id = guardado("auth0|ana")
        asset.failWith = "connection refused"

        original(id, "auth0|ana").andExpect {
            status { isBadGateway() }
            jsonPath("$.message") { exists() }
        }
    }

    // 500 y no 502: el asset service contestó bien, lo que quedó mal son nuestros datos
    @Test
    fun `GET original de una fila sin contenido responde 500`() {
        val id = guardado("auth0|ana")
        asset.clear()

        original(id, "auth0|ana").andExpect { status { isInternalServerError() } }
    }

    @Test
    fun `GET original con un token sin sub responde 401`() {
        mockMvc
            .get("/snippets/${UUID.randomUUID()}/original") {
                with(jwt().jwt { token -> token.claims { it.remove("sub") } }.authorities(READ))
            }.andExpect { status { isUnauthorized() } }
    }

    private fun guardado(ownerId: String): UUID {
        val id = UUID.randomUUID()
        asset.put(id, ORIGINAL)
        repository.save(Snippet(id, ownerId, "Saludo", "Pide un nombre", "printscript", "1.1"))
        return id
    }

    private fun original(
        id: UUID,
        sub: String,
    ) = mockMvc.get("/snippets/$id/original") { with(jwt().jwt { it.subject(sub) }.authorities(READ)) }

    private fun leer(
        id: UUID,
        sub: String,
    ) = mockMvc.get("/snippets/$id") { with(jwt().jwt { it.subject(sub) }.authorities(READ)) }

    private companion object {
        val READ = SimpleGrantedAuthority("SCOPE_read:snippets")
        const val ORIGINAL = "let x:number=20;"
        const val FORMATEADO = "let x: number = 20;"
    }
}
