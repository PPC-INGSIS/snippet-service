package snippetsearcher.snippets.jobs

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.connection.stream.StreamRecords
import org.springframework.data.redis.core.RedisTemplate
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sin Redis: se le entregan los mensajes a mano, como haría la librería, desde un hilo que hace de
 * event loop de Lettuce. Lo que se prueba es en qué hilo corre el trabajo, no la cola.
 */
class JobStreamConsumerTest {
    private val consumidores = mutableListOf<Prueba>()

    @AfterEach
    fun cerrar() {
        consumidores.forEach { it.destroy() }
    }

    private inner class Prueba(
        private val alProcesar: (String) -> Unit,
    ) : JobStreamConsumer("stream", "grupo", RedisTemplate(), "prueba") {
        init {
            consumidores += this
        }

        override fun handle(value: String) = alProcesar(value)

        // Lo que hace la librería con cada mensaje
        fun entregar(value: String) = onMessage(StreamRecords.newRecord().ofObject(value).withStreamKey("stream"))

        fun fallarLectura(error: Throwable) {
            Mono.from(options().resumeFunction.apply(error)).block(Duration.ofSeconds(5))
        }
    }

    // El deadlock de #102: el trabajo bloquea, y si corriera en el hilo que entrega, ese hilo no vuelve
    @Test
    fun `entregar un mensaje vuelve enseguida aunque el trabajo bloquee`() {
        val liberar = CountDownLatch(1)
        val terminado = CountDownLatch(1)
        var hiloDelTrabajo = ""
        val consumidor =
            Prueba {
                hiloDelTrabajo = Thread.currentThread().name
                liberar.await(5, TimeUnit.SECONDS)
                terminado.countDown()
            }

        val eventLoop = thread(name = "lettuce-nioEventLoop-prueba") { consumidor.entregar("1") }
        eventLoop.join(TimeUnit.SECONDS.toMillis(1))

        assertFalse(eventLoop.isAlive, "el hilo que entrega quedó esperando al trabajo")
        liberar.countDown()
        assertTrue(terminado.await(5, TimeUnit.SECONDS))
        assertEquals("job-prueba", hiloDelTrabajo)
    }

    @Test
    fun `procesa los mensajes de a uno y en el orden en que llegan`() {
        val procesados = CopyOnWriteArrayList<String>()
        val enCurso = AtomicInteger()
        val maximo = AtomicInteger()
        val terminado = CountDownLatch(5)
        val consumidor =
            Prueba {
                maximo.accumulateAndGet(enCurso.incrementAndGet()) { a, b -> maxOf(a, b) }
                Thread.sleep(10)
                procesados += it
                enCurso.decrementAndGet()
                terminado.countDown()
            }

        (1..5).forEach { consumidor.entregar("$it") }

        assertTrue(terminado.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("1", "2", "3", "4", "5"), procesados.toList())
        // De a uno: es lo que dosifica las llamadas a PrintScript
        assertEquals(1, maximo.get())
    }

    @Test
    fun `un mensaje que falla no frena a los que vienen despues`() {
        val terminado = CountDownLatch(1)
        val consumidor =
            Prueba {
                if (it == "malo") error("falló")
                terminado.countDown()
            }

        consumidor.entregar("malo")
        consumidor.entregar("bueno")

        assertTrue(terminado.await(5, TimeUnit.SECONDS))
    }

    // Una excepción que se escapara de onMessage cortaría la suscripción entera
    @Test
    fun `un mensaje que llega con el consumidor cerrado se descarta sin lanzar`() {
        val consumidor = Prueba { error("no tendría que correr") }
        consumidor.destroy()

        consumidor.entregar("tarde")
    }

    @Test
    fun `un error al leer de Redis no corta la recepcion`() {
        val consumidor = Prueba { error("no tendría que correr") }

        consumidor.fallarLectura(RedisConnectionFailureException("Redis caído"))
    }
}
