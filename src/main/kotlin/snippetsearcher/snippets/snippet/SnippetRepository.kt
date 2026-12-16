package snippetsearcher.snippets.snippet

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional
import snippetsearcher.snippets.language.LintViolation
import java.util.UUID

// JpaSpecificationExecutor es lo que permite armar la consulta del listado con los filtros
// que vinieron y nada más, y devuelve la página junto con el total en una sola llamada
interface SnippetRepository :
    JpaRepository<Snippet, UUID>,
    JpaSpecificationExecutor<Snippet> {
    // El dueño es parte de la búsqueda y no un chequeo aparte: así "no es tuyo" y "no existe"
    // son el mismo resultado, y nadie puede distinguirlos por un descuido en el código que sigue
    fun findByIdAndOwnerId(
        id: UUID,
        ownerId: String,
    ): Snippet?

    // Solo esa columna: guardar la entidad entera pisaría lo que otro pedido le cambió mientras se linteaba

    /**
     * Marca todos los snippets de un usuario con un estado de linteo, en una sola sentencia.
     *
     * Masivo y no uno por uno porque es lo que corre dentro del pedido del usuario al cambiar una
     * regla: con 200 snippets serían 200 updates antes de poder contestar.
     */
    @Modifying
    @Transactional
    @Query("UPDATE Snippet s SET s.lintStatus = :status WHERE s.ownerId = :ownerId")
    fun markLintPending(
        ownerId: String,
        status: LintStatus,
    ): Int

    @Query("SELECT s.id FROM Snippet s WHERE s.ownerId = :ownerId")
    fun idsOf(ownerId: String): List<UUID>

    @Modifying
    @Transactional
    @Query("UPDATE Snippet s SET s.lintStatus = :status WHERE s.id = :id")
    fun updateLintStatus(
        id: UUID,
        status: LintStatus,
    )

    @Modifying
    @Transactional
    @Query("UPDATE Snippet s SET s.lintStatus = :status, s.lintViolations = :violations WHERE s.id = :id")
    fun updateLint(
        id: UUID,
        status: LintStatus,
        violations: List<LintViolation>,
    )
}
