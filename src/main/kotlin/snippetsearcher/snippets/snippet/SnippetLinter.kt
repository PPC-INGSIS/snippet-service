package snippetsearcher.snippets.snippet

import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import snippetsearcher.snippets.language.LanguageCatalog
import snippetsearcher.snippets.language.LintResult
import snippetsearcher.snippets.language.RuleKind
import snippetsearcher.snippets.rules.RuleService

@Component
class SnippetLinter(
    private val repository: SnippetRepository,
    private val languages: LanguageCatalog,
    private val rules: RuleService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Linteo el snippet y devuelve el estado que le dejó.
     *
     * Nunca lanza: si no se puede lintear, el snippet queda PENDING y el pedido de quien llamó sale
     * igual. PENDING es, además, lo que le dice a un trabajo en segundo plano que no hubo resultado y
     * que vale la pena reintentar (#36).
     */
    fun lint(
        snippet: Snippet,
        content: String,
    ): LintStatus =
        try {
            val result = violations(snippet, content)
            val status = statusOf(snippet, result)
            repository.updateLint(snippet.id, status, (result as? LintResult.Linted)?.violations.orEmpty())
            snippet.lintStatus = status
            status
        } catch (failure: DataAccessException) {
            databaseFailed(snippet, failure)
        } catch (failure: TransactionException) {
            databaseFailed(snippet, failure)
        }

    /**
     * Las violaciones del contenido con la versión del snippet y las reglas de linteo activas de su
     * dueño, sin guardar nada. `null` si el lenguaje del snippet no está en el catálogo.
     */
    private fun violations(
        snippet: Snippet,
        content: String,
    ): LintResult? {
        val language =
            languages.find(snippet.language) ?: run {
                log.warn("No se linteó el snippet {}: su lenguaje no está en el catálogo", snippet.id)
                return null
            }
        val active = rules.activeRules(snippet.ownerId, snippet.language, RuleKind.LINT)
        return language.lint(snippet.version, content, active)
    }

    // FAILED no se arregla reintentando: el lenguaje no puede lintearlo así como está.
    // PENDING sí: el servicio del lenguaje falló y otro intento puede funcionar
    private fun statusOf(
        snippet: Snippet,
        result: LintResult?,
    ): LintStatus =
        when (result) {
            null -> LintStatus.FAILED
            is LintResult.Linted -> if (result.violations.isEmpty()) LintStatus.COMPLIANT else LintStatus.NOT_COMPLIANT
            is LintResult.Rejected -> {
                log.warn("El lenguaje rechazó lintear el snippet {}: {}", snippet.id, result.message)
                LintStatus.FAILED
            }
            is LintResult.Failed -> {
                log.warn("No se pudo lintear el snippet {}: {}", snippet.id, result.message)
                LintStatus.PENDING
            }
        }

    private fun databaseFailed(
        snippet: Snippet,
        failure: RuntimeException,
    ): LintStatus {
        log.warn("Falló la base al lintear el snippet {}: queda pendiente", snippet.id, failure)
        snippet.lintStatus = LintStatus.PENDING
        return LintStatus.PENDING
    }
}
