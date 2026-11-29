package snippetsearcher.snippets.jobs

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import kotlin.test.assertEquals

/**
 * Que `@JobConsumer` se pueda apagar, y que apagado sea solo cuando se pide.
 *
 * La mitad que importa es la de producción: sin la propiedad, el consumidor tiene que levantarse. Si
 * no, ningún trabajo se haría y nada fallaría al arrancar, solo quedarían todos en `QUEUED`.
 *
 * Es con `ApplicationContextRunner` y no con `@SpringBootTest` porque lo que se prueba es la condición,
 * no la aplicación: un contexto mínimo con un consumidor de mentira alcanza y no levanta base ni Redis.
 */
class JobConsumerTest {
    private val runner = ApplicationContextRunner().withUserConfiguration(ConsumidorDePrueba::class.java)

    @Test
    fun `sin la propiedad el consumidor se levanta`() {
        runner.run { assertEquals(1, it.getBeansOfType(ConsumidorDePrueba::class.java).size) }
    }

    @Test
    fun `con la propiedad en true el consumidor se levanta`() {
        runner
            .withPropertyValues("snippets.jobs.consumers-enabled=true")
            .run { assertEquals(1, it.getBeansOfType(ConsumidorDePrueba::class.java).size) }
    }

    @Test
    fun `con la propiedad en false el consumidor no se levanta`() {
        runner
            .withPropertyValues("snippets.jobs.consumers-enabled=false")
            .run { assertEquals(0, it.getBeansOfType(ConsumidorDePrueba::class.java).size) }
    }

    @JobConsumer
    class ConsumidorDePrueba
}
