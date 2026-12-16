package snippetsearcher.snippets.security

import jakarta.servlet.DispatcherType
import jakarta.servlet.RequestDispatcher
import jakarta.servlet.ServletException
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.options
import org.springframework.test.web.servlet.post
import snippetsearcher.snippets.TestcontainersConfiguration
import snippetsearcher.snippets.printscript.FakePrintScriptConfiguration

// Mismos @Import que SnippetControllerTest: Spring reusa ese contexto en vez de levantar otro
@Import(TestcontainersConfiguration::class, FakePrintScriptConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
class SecurityConfigurationTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `un pedido sin token responde 401`() {
        mockMvc
            .post("/snippets") {
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isUnauthorized() }
            }
    }

    @Test
    fun `el healthcheck de readiness responde sin token`() {
        mockMvc
            .get("/actuator/health/readiness")
            .andExpect {
                status { isOk() }
            }
    }

    @Test
    fun `sin los headers de nginx, el 401 apunta a la URL interna`() {
        mockMvc
            .get("/snippets")
            .andExpect {
                status { isUnauthorized() }
                header {
                    string(
                        "WWW-Authenticate",
                        containsString("resource_metadata=\"http://localhost/.well-known/oauth-protected-resource\""),
                    )
                }
            }
    }

    @Test
    fun `con los headers de nginx, el 401 apunta a la URL publica con https y el prefijo api`() {
        mockMvc
            .get("/snippets") {
                header("X-Forwarded-Proto", "https")
                header("X-Forwarded-Prefix", "/api")
            }.andExpect {
                status { isUnauthorized() }
                header {
                    string(
                        "WWW-Authenticate",
                        allOf(
                            containsString("https://localhost"),
                            containsString("/api/.well-known/oauth-protected-resource"),
                        ),
                    )
                }
            }
    }

    @Test
    fun `crear un snippet con solo read_snippets responde 403`() {
        mockMvc
            .post("/snippets") {
                with(jwt().authorities(SimpleGrantedAuthority("SCOPE_read:snippets")))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isForbidden() }
            }
    }

    @Test
    fun `listar usuarios con solo write_snippets responde 403`() {
        mockMvc
            .get("/users") { with(jwt().authorities(SimpleGrantedAuthority("SCOPE_write:snippets"))) }
            .andExpect {
                status { isForbidden() }
            }
    }

    // --- CORS (el origen permitido, https://ui.test, está en config/application.properties de test) ---

    @Test
    fun `el preflight desde un origen permitido responde sin token y con los headers de CORS`() {
        mockMvc
            .options("/snippets") {
                header("Origin", "https://ui.test")
                header("Access-Control-Request-Method", "POST")
                header("Access-Control-Request-Headers", "authorization,content-type")
            }.andExpect {
                status { isOk() }
                header { string("Access-Control-Allow-Origin", "https://ui.test") }
            }
    }

    @Test
    fun `el preflight desde un origen que no esta en la lista responde 403`() {
        mockMvc
            .options("/snippets") {
                header("Origin", "https://otro.test")
                header("Access-Control-Request-Method", "POST")
            }.andExpect {
                status { isForbidden() }
                header { doesNotExist("Access-Control-Allow-Origin") }
            }
    }

    @Test
    fun `un pedido desde un origen que no esta en la lista lo frena CORS antes que la autenticacion`() {
        mockMvc
            .post("/snippets") {
                header("Origin", "https://otro.test")
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isForbidden() }
            }
    }

    @Test
    fun `un pedido del mismo origen no pasa por CORS y llega a la autenticacion`() {
        // MockMvc atiende en http://localhost: el navegador de la propia UI manda su mismo origen
        mockMvc
            .post("/snippets") {
                header("Origin", "http://localhost")
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isUnauthorized() }
            }
    }

    @Test
    fun `el endpoint de error de prueba no pide token y termina en la excepcion`() {
        // MockMvc no arma la página de error de Spring Boot: la excepción sin atrapar sale del pedido.
        // Si la seguridad lo frenara, respondería 401 y no habría excepción
        val error = assertThrows<ServletException> { mockMvc.get("/debug/error") }
        assertInstanceOf(IllegalStateException::class.java, error.cause)
    }

    @Test
    fun `el forward interno a error no pide token y responde el 500`() {
        // Simula lo que hace Spring Boot después de una excepción sin atrapar: un pedido a /error de tipo ERROR.
        // MockMvc no hace ese forward solo, por eso el test de /debug/error no detectaba el 401
        mockMvc
            .get("/error") {
                with { request ->
                    request.dispatcherType = DispatcherType.ERROR
                    request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500)
                    request
                }
            }.andExpect {
                status { isInternalServerError() }
            }
    }
}
