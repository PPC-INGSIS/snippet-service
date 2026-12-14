package snippetsearcher.snippets.security

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Lo que decide el bean con cada lista, sin levantar Spring. El comportamiento con pedidos de verdad
// (preflight, origen permitido y no permitido) está en SecurityConfigurationTest
class CorsConfigurationSourceTest {
    private val configuration = SecurityConfiguration()

    @Test
    fun `sin origenes configurados no habilita ninguno`() {
        val source = configuration.corsConfigurationSource(emptyList())

        assertTrue(source.corsConfigurations.isEmpty())
    }

    @Test
    fun `ignora los espacios y los elementos vacios de la lista`() {
        val source = configuration.corsConfigurationSource(listOf(" https://ui.test ", ""))

        assertEquals(listOf("https://ui.test"), source.corsConfigurations.getValue("/**").allowedOrigins)
    }

    @Test
    fun `no acepta el comodin`() {
        assertFailsWith<IllegalArgumentException> {
            configuration.corsConfigurationSource(listOf("https://ui.test", "*"))
        }
    }
}
