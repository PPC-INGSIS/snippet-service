package snippetsearcher.snippets.security

import jakarta.servlet.DispatcherType
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.Customizer.withDefaults
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/**
 * Quién puede entrar. Validar el token (firma, iss, aud, exp) lo configura application.properties;
 * acá se decide qué rutas lo exigen y con qué scope (presentación de Auth0, diap. 48).
 * La regla sale del método HTTP: leer pide read:snippets y cambiar, write:snippets.
 */
@Configuration
class SecurityConfiguration {
    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            // CORS va antes que la autenticación: el preflight (OPTIONS) del navegador llega sin token,
            // y sin esto daría 401. Toma el bean corsConfigurationSource de abajo
            .cors(withDefaults())
            .authorizeHttpRequests {
                it
                    // Spring Boot arma la respuesta de un error con un forward interno a /error, que también pasa
                    // por la seguridad. Sin esto caería en el GET de abajo y un 500 sin token llegaría como 401.
                    // No abre nada: a ese forward solo se llega si el pedido original ya pasó la seguridad
                    .dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    // El healthcheck de Swarm pega sin token: con 401 marcaría sano al contenedor como caído.
                    // Antes del GET de abajo: Spring usa la primera regla que coincide, y el healthcheck es un GET
                    .requestMatchers("/actuator/health/**")
                    .permitAll()
                    // El handshake del WebSocket entra sin token: al abrir un WebSocket el browser no
                    // puede mandar headers, así que no hay dónde poner el Bearer. Lo autentica el
                    // handler con el primer mensaje, y hasta entonces no se ejecuta nada.
                    // Va antes del GET de abajo, que si no se lo come: el handshake también es un GET
                    .requestMatchers(HttpMethod.GET, "/snippets/*/execution")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/debug/bad-gateway")
                    .permitAll()
                    // Endpoint de prueba para ver un 500 en New Relic: público para poder llamarlo sin token.
                    // Temporal, no va a prod. Va antes del GET de abajo, que si no se lo come
                    .requestMatchers(HttpMethod.GET, "/debug/error")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/**")
                    .hasAuthority("SCOPE_read:snippets")
                    .anyRequest()
                    .hasAuthority("SCOPE_write:snippets")
            }.oauth2ResourceServer { it.jwt(withDefaults()) }
            // Con Bearer no hay sesión: cada pedido trae su token y cualquier réplica lo valida
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            // CSRF abusa de las cookies que el browser manda solo; el header Authorization no se manda solo
            .csrf { it.disable() }
        return http.build()
    }

    /**
     * Qué orígenes del navegador pueden llamar a la API (CORS). Detrás de nginx la UI y la API comparten
     * dominio, así que hoy no hay pedidos entre orígenes, pero la cátedra pide configurarlo igual.
     * La lista sale del entorno (snippets.cors.allowed-origins). Vacía, que es el default, no habilita ninguno.
     */
    @Bean
    fun corsConfigurationSource(
        @Value("\${snippets.cors.allowed-origins:}") allowedOrigins: List<String>,
    ): UrlBasedCorsConfigurationSource {
        val origins = allowedOrigins.map { it.trim() }.filter { it.isNotEmpty() }
        // El comodín abriría la API a cualquier página: con eso, configurar CORS no protegería nada
        require("*" !in origins) { "snippets.cors.allowed-origins no acepta *: listá los orígenes exactos" }
        val source = UrlBasedCorsConfigurationSource()
        if (origins.isEmpty()) return source
        val configuration =
            CorsConfiguration().apply {
                this.allowedOrigins = origins
                allowedMethods = listOf("GET", "POST", "PUT", "DELETE")
                allowedHeaders = listOf("Authorization", "Content-Type")
                // El token va en un header, no en una cookie: no hay credenciales que el navegador mande solo
                allowCredentials = false
                maxAge = PREFLIGHT_MAX_AGE_SECONDS
            }
        source.registerCorsConfiguration("/**", configuration)
        return source
    }

    private companion object {
        // Segundos que el navegador recuerda la respuesta del preflight: menos OPTIONS de ida y vuelta
        const val PREFLIGHT_MAX_AGE_SECONDS = 300L
    }
}
