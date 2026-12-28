package cn.enaium.jimmer.buddy.compiler

import cn.enaium.jimmer.buddy.utility.*
import cn.enaium.jimmer.buddy.storage.JimmerBuddySetting
import com.intellij.ide.impl.isTrusted
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.psi.PsiElement
import java.lang.reflect.InvocationTargetException
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

data class Diagnostic(val line: Int, val column: Int, val message: String)
data class Output(val sources: List<Source> = emptyList(), val diagnostic: Diagnostic? = null)

// Only plugin-owned data and IntelliJ types cross the loader boundary. No compiler state is shared.
interface CompilerAdapter {
    fun generate(target: CompilerTarget, files: Set<Path>): List<Source>
    fun dto(target: CompilerTarget, path: Path, text: String, name: String?, inspect: Boolean): Output
    fun metadata(target: CompilerTarget, name: String): CommonImmutableType?
    fun modifiers(): List<String>
    fun specificationFunctions(): List<String>
}

@Service(Service.Level.PROJECT)
class CompilerRuntime(private val project: Project) : Disposable {
    private data class Key(val files: Map<String, Path>, val backend: Backend, val dynamic: Boolean)
    private val adapters = ConcurrentHashMap<Key, CompilerAdapter>()
    private val reported = ConcurrentHashMap.newKeySet<String>()
    private var roots = -1L

    // A resync invalidates both successful resolutions and negative diagnostics.
    @Synchronized
    private fun refresh() {
        val current = ProjectRootModificationTracker.getInstance(project).modificationCount
        if (current != roots) {
            dispose()
            roots = current
        }
    }

    fun <T> use(path: Path, backend: Backend? = null, block: (CompilerTarget, CompilerAdapter) -> T): T? {
        if (project.isDisposed || !project.isTrusted()) return null
        refresh()
        var label = path.parent.toString()
        try {
            val target = VersionResolver.resolve(project, path, backend)
            if (target == null) {
                if (backend == null) warn("$label: no unique Jimmer processor. Check the module and sync dependencies.")
                return null
            }
            label = "${target.module.name} ${target.backend} ${target.version}"
            // Identical verified artifacts can share the stateless adapter. Options and PSI are per call.
            val dynamic = JimmerBuddySetting.INSTANCE.state.projectCompiler
            val adapter = adapters.computeIfAbsent(Key(target.jars, target.backend, dynamic)) {
                val loader = if (dynamic) CompilerLoader(target.version, target.jars) else {
                    check(target.version == org.babyfish.jimmer.currentVersion()) {
                        "Project compiler disabled and bundled Jimmer version differs"
                    }
                    CompilerRuntime::class.java.classLoader
                }
                val type = if (target.backend == Backend.APT) "AptAdapter" else "KspAdapter"
                loader.loadClass("cn.enaium.jimmer.buddy.compiler.impl.$type")
                    .getDeclaredConstructor().newInstance() as CompilerAdapter
            }
            val thread = Thread.currentThread()
            val before = thread.contextClassLoader
            return try {
                thread.contextClassLoader = adapter.javaClass.classLoader
                block(target, adapter)
            } finally {
                thread.contextClassLoader = before
            }
        } catch (failure: Throwable) {
            val cause = if (failure is InvocationTargetException) failure.cause ?: failure else failure
            if (cause is ControlFlowException || cause is CancellationException ||
                (cause is Error && cause !is LinkageError)) throw cause
            warn("$label: ${cause.javaClass.simpleName}: ${cause.message}")
            return null
        }
    }

    private fun warn(message: String) {
        if (reported.add(message)) project.workspace().log.warn(message)
    }

    override fun dispose() {
        adapters.clear()
        reported.clear()
    }
}

fun Project.compilers(): CompilerRuntime = getService(CompilerRuntime::class.java)

fun PsiElement.dtoModifiers(): List<String> {
    val path = containingFile.originalFile.virtualFile?.toNioPath() ?: return emptyList()
    return project.compilers().use(path) { _, adapter -> adapter.modifiers() }.orEmpty()
}
