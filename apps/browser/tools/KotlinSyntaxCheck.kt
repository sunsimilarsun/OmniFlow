import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtPsiFactory

/** Syntax parsing only. Does not resolve symbols, typecheck Android, run Gradle or produce an APK. */
fun main(args: Array<String>) {
    val disposable = Disposer.newDisposable("browser-source-syntax")
    try {
        val environment = KotlinCoreEnvironment.createForProduction(disposable,
            CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
        val factory = KtPsiFactory(environment.project, false)
        val broken = factory.createFile("Broken.kt", "fun broken( { val x = }")
        check(PsiTreeUtil.collectElementsOfType(broken, PsiErrorElement::class.java).isNotEmpty())
        println("SELF_TEST: malformed Kotlin detected")
        var files = 0
        var errors = 0
        for (directory in args) Files.walk(Path.of(directory)).use { paths ->
            paths.filter { Files.isRegularFile(it) && (it.toString().endsWith(".kt") || it.toString().endsWith(".kts")) }
                .sorted().forEach { path ->
                    files++
                    val source = Files.readString(path)
                    val parsed = factory.createFile(path.fileName.toString(), source)
                    val problems = PsiTreeUtil.collectElementsOfType(parsed, PsiErrorElement::class.java)
                    for (problem in problems) {
                        errors++
                        val line = source.take(problem.textOffset).count { it == '\n' } + 1
                        println("ERROR $path:$line ${problem.errorDescription}")
                    }
                }
        }
        println("SYNTAX_PARSE_ONLY: files=$files errors=$errors; no Android typecheck/build/install performed")
        check(errors == 0) { "Kotlin syntax errors were found" }
    } finally { Disposer.dispose(disposable) }
}
