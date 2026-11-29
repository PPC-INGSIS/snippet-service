package snippetsearcher.snippets.jobs

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

/**
 * Un consumidor de trabajos: un `@Component` que se levanta solo si `snippets.jobs.consumers-enabled`
 * no está en `false`.
 *
 * Por defecto está prendido, y en producción tiene que estarlo: sin consumidores nadie hace los
 * trabajos. Se apaga en los tests que no prueban trabajos, por lo mismo que ahí no corre el barrido:
 * un trabajo en segundo plano toca los fakes que el test está mirando (`lastContent`, `gets`,
 * `count()`), y el resultado depende de quién llega primero.
 *
 * Es una anotación y no la condición repetida en cada consumidor para que un consumidor nuevo no
 * pueda olvidársela: usar esta es la forma de declararlo.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Component
@ConditionalOnProperty(name = ["snippets.jobs.consumers-enabled"], havingValue = "true", matchIfMissing = true)
annotation class JobConsumer
