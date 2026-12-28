package cn.enaium.jimmer.buddy.compiler

import cn.enaium.jimmer.buddy.extensions.gradle.ksp.KspData
import cn.enaium.jimmer.buddy.utility.findProjectDir
import com.intellij.compiler.CompilerConfiguration
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.modules
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderEnumerator
import org.jetbrains.plugins.gradle.util.GradleUtil
import java.io.File
import java.nio.file.Path

enum class Backend { APT, KSP }

data class CompilerTarget(
    val module: Module,
    val src: String,
    val backend: Backend,
    val version: String,
    val jars: Map<String, Path>,
    val options: Map<String, String>
)

/** Match full artifact names. In particular core-kotlin must never be treated as core. */
object VersionResolver {
    private val artifact = Regex("""jimmer-(core|core-kotlin|sql|sql-kotlin|apt|ksp|dto-compiler)-(\d+\.\d+\.\d+.*?)\.jar""")

    fun resolve(project: Project, path: Path, requested: Backend? = null): CompilerTarget? {
        val root = findProjectDir(path) ?: return null
        val relative = root.relativize(path)
        if (relative.nameCount < 3 || relative.getName(0).toString() != "src") return null
        val src = relative.getName(1).toString()
        val sourceRoot = root.resolve("src").resolve(src)
        // DTO directories are often not IDEA source roots. Match their sibling Java/Kotlin roots.
        val modules = project.modules.filter { module ->
            ModuleRootManager.getInstance(module).sourceRoots.any { it.toNioPath().startsWith(sourceRoot) }
        }
        val module = modules.singleOrNull() ?: modules.singleOrNull { it.name.endsWith(".$src") } ?: return null
        val data = GradleUtil.findGradleModuleData(module)?.children
            ?.firstOrNull { it.key == KspData.KEY }?.data as? KspData
        val apt = CompilerConfiguration.getInstance(project).getAnnotationProcessingConfiguration(module)
        val processors = data?.processors.orEmpty()
        val prefix = if (src == "main") "" else src
        val aptPaths = processors[if (prefix.isEmpty()) "annotationProcessor" else prefix + "AnnotationProcessor"]
            ?: apt.processorPath.split(File.pathSeparator).filter { it.isNotBlank() }
        val suffix = prefix.replaceFirstChar { it.uppercase() }
        val kspPaths = processors["ksp${suffix}KotlinProcessorClasspath"]
            ?: processors["kspKotlin${suffix}ProcessorClasspath"]
            ?: processors["ksp${suffix}KotlinJvmProcessorClasspath"].orEmpty()

        val candidates = mapOf(Backend.APT to aptPaths, Backend.KSP to kspPaths).filter { (backend, files) ->
            files.any { File(it).name.startsWith("jimmer-${backend.name.lowercase()}-") }
        }
        val backend = requested ?: candidates.keys.singleOrNull() ?: return null
        val files = candidates[backend] ?: return null
        val runtime = OrderEnumerator.orderEntries(module).recursively().librariesOnly().classesRoots
            .mapNotNull { artifact.matchEntire(it.name)?.groupValues?.get(2) }.toSet()
        val (version, jars) = match(files.map { Path.of(it) }, backend, runtime)
        return CompilerTarget(module, src, backend, version, jars,
            if (backend == Backend.APT) apt.processorOptions.toMap() else data?.arguments.orEmpty())
    }

    fun match(files: List<Path>, backend: Backend, runtime: Set<String>): Pair<String, Map<String, Path>> {
        val paths = mutableMapOf<String, Path>()
        val versions = runtime.toMutableSet()
        for (file in files.distinct()) {
            val (module, version) = artifact.matchEntire(file.fileName.toString())?.destructured ?: continue
            versions.add(version)
            check(paths.put(module, file) == null) { "Duplicate jimmer-$module" }
        }
        check(runtime.isNotEmpty() && versions.size == 1) { "Missing or conflicting Jimmer versions: $versions" }
        val required = listOf("core", "dto-compiler", backend.name.lowercase())
        return versions.single() to required.associateWith { paths[it] ?: error("Missing jimmer-$it on processor path") }
    }
}
