package snippetsearcher.snippets.snippet

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import snippetsearcher.snippets.language.LintViolation
import java.util.UUID

@Entity
@Table(name = "snippets")
class Snippet(
    @Id
    val id: UUID,
    @Column(name = "owner_id", nullable = false)
    val ownerId: String,
    @Column(nullable = false)
    var name: String,
    @Column(nullable = false)
    var description: String,
    @Column(nullable = false)
    var language: String,
    @Column(nullable = false)
    var version: String,
) {
    @Enumerated(EnumType.STRING)
    @Column(name = "lint_status", nullable = false)
    var lintStatus: LintStatus = LintStatus.PENDING

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "lint_violations", nullable = false)
    var lintViolations: List<LintViolation> = emptyList()
}
