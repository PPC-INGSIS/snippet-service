package snippetsearcher.snippets.jobs

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

/**
 * Habilita las tareas programadas, que hoy es una sola: el barrido que vuelve a encolar los trabajos
 * que quedaron a medias ([JobSweeper]).
 *
 * Acá y no en la clase de la aplicación para que se vea que el scheduler existe por esto, y para que
 * un test pueda levantar el contexto sin tareas corriendo si alguna vez molesta.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class JobsConfiguration
