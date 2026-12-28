package cn.enaium.jimmer.buddy.compiler.impl

import cn.enaium.jimmer.buddy.compiler.*
import cn.enaium.jimmer.buddy.utility.*
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import org.babyfish.jimmer.dto.compiler.*
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.psi.KtClass
import java.io.StringReader
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Path
import kotlin.io.path.name

// The PSI facades resolve referenced types lazily, always within the requesting module.
private val scopes = ThreadLocal<GlobalSearchScope>()
fun compilerScope(): GlobalSearchScope = checkNotNull(scopes.get())
fun Project.compilerJavaClass(name: String) = JavaPsiFacade.getInstance(this).findClass(name, compilerScope())
fun Project.compilerKtClass(name: String) =
    KotlinFullClassNameIndex[name, this, compilerScope()].firstOrNull() as? KtClass

fun <T> CompilerTarget.scoped(block: Project.() -> T): T {
    val previous = scopes.get()
    scopes.set(module.getModuleWithDependenciesAndLibrariesScope(src == "test"))
    return try {
        module.project.block()
    } finally {
        if (previous != null) scopes.set(previous) else scopes.remove()
    }
}

abstract class Bridge : CompilerAdapter {
    override fun specificationFunctions() = Constants.QBE_FUNC_NAMES.toList()
    override fun modifiers() = DtoModifier.values().map { it.name.lowercase() }

    // DTO inspection and generation must compile the same unsaved document.
    override fun dto(target: CompilerTarget, path: Path, text: String, name: String?, inspect: Boolean): Output =
        target.scoped {
            try {
                Output(compile(target, DtoInput.file(path, text), name, inspect))
            } catch (e: Exception) {
                // Constructor-time syntax errors are wrapped by reflection.
                val cause = if (e is InvocationTargetException) e.cause else e
                if (cause !is DtoAstException) throw e
                Output(diagnostic = Diagnostic(cause.lineNumber - 1, cause.colNumber, cause.message.orEmpty().substringAfter(" : ")))
            }
        }

    abstract fun compile(target: CompilerTarget, file: DtoFile, name: String?, inspect: Boolean): List<Source>
}

// Each defining loader caches its own full JVM signatures. Check the input and
// compiler separately: Jimmer 0.11.0 has the new compiler but the old input.
object DtoInput {
    private val source = try {
        Class.forName("org.babyfish.jimmer.dto.compiler.DtoSource")
    } catch (_: ClassNotFoundException) {
        Class.forName("org.babyfish.jimmer.dto.compiler.OsFile")
    }
    private val ctor = DtoFile::class.java.getConstructor(
        source, String::class.java, String::class.java, List::class.java, String::class.java
    )

    fun file(path: Path, text: String): DtoFile {
        val reader = Proxy.newProxyInstance(source.classLoader, arrayOf(source)) { proxy, method, args ->
            when (method.name) {
                "openReader" -> StringReader(text)
                "getName" -> path.name
                "getAbsolutePath", "toString" -> path.toString()
                "equals" -> proxy === args?.first()
                "hashCode" -> path.hashCode()
                else -> error("Unsupported DTO source method: $method")
            }
        }
        val root = checkNotNull(findProjectDir(path))
        return ctor.newInstance(reader, root.name, root.relativize(path.parent).joinToString("/"), emptyList<String>(), path.name)
    }
}
