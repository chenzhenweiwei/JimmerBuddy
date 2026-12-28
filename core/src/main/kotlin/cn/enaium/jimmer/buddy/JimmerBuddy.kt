/*
 * Copyright 2025 Enaium
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.enaium.jimmer.buddy

import cn.enaium.jimmer.buddy.extensions.index.*
import cn.enaium.jimmer.buddy.extensions.wizard.JimmerProjectModel
import cn.enaium.jimmer.buddy.service.NavigationService
import cn.enaium.jimmer.buddy.service.PsiService
import cn.enaium.jimmer.buddy.service.UiService
import cn.enaium.jimmer.buddy.storage.JimmerBuddySetting
import cn.enaium.jimmer.buddy.utility.*
import cn.enaium.jimmer.buddy.compiler.*
import com.intellij.openapi.application.EDT
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.observable.properties.GraphProperty
import com.intellij.openapi.progress.withBackgroundProgress
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.indexing.ID
import kotlinx.coroutines.*
import org.jetbrains.kotlin.idea.core.util.toVirtualFile
import java.nio.file.Path
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.*


/**
 * @author Enaium
 */
object JimmerBuddy {

    const val NAME = "JimmerBuddy"
    const val JIMMER_NAME = "Jimmer"
    const val DTO_NAME = "Jimmer DTO"
    const val DTO_LANGUAGE_ID = "JimmerBuddy.DTO"
    val PROJECT_MODEL_PROP_KEY = Key<GraphProperty<JimmerProjectModel>>("jimmer_project_model")

    object Indexes {
        val CLASS_KIND = ID.create<String, ClassKindIndex.Kind>(ClassKindIndex::class.qualifiedName!!)
    }

    object Icons {
        object Nodes
        object Databases
    }

    const val INFO_GROUP_ID = "JimmerBuddy.NotificationGroup"


    object Services {
        val PSI: PsiService = ServiceLoader.load(PsiService::class.java, JimmerBuddy::class.java.classLoader).first()
        val UI: UiService = ServiceLoader.load(UiService::class.java, JimmerBuddy::class.java.classLoader).first()
        val NAVIGATION: NavigationService =
            ServiceLoader.load(NavigationService::class.java, JimmerBuddy::class.java.classLoader).first()
    }

    private val workspaces = ConcurrentHashMap<Project, Workspace>()

    fun getWorkspace(project: Project): Workspace {
        return workspaces[project] ?: Workspace(project).also {
            workspaces[project] = it
            Disposer.register(project, it)
        }
    }

    data class GenerateProject(
        val projectDir: Path,
        val sourceFiles: Set<Path>,
        val src: String
    ) {
        companion object {
            suspend fun generate(
                projects: Set<Path>,
                sourceRootTypes: List<SourceRootType>
            ): Set<GenerateProject> =
                sourceRootTypes.map { generate(projects, it) }.flatten().toSet()

            suspend fun generate(
                projects: Set<Path>,
                sourceRootType: SourceRootType
            ): Set<GenerateProject> =
                withContext(Dispatchers.IO) {
                    projects.map { project ->
                        JimmerBuddySetting.INSTANCE.state.srcSets.split(",").map { src ->
                            GenerateProject(
                                projectDir = project,
                                project.resolve("src/${src}/${sourceRootType.dir}").walk()
                                    .filter { it.extension == sourceRootType.extension }.toSet(),
                                src
                            )
                        }
                    }.flatten().toSet()
                }

            suspend fun generate(sourceFile: Path, sourceRootTypes: List<SourceRootType>): Set<GenerateProject> =
                sourceRootTypes.map { generate(sourceFile, it) }.flatten().toSet()

            suspend fun generate(sourceFile: Path, sourceRootType: SourceRootType): Set<GenerateProject> =
                withContext(Dispatchers.IO) {
                    setOfNotNull(findProjectDir(sourceFile)?.let { project ->
                        project.resolve("src").toFile().walk().maxDepth(1)
                            .find { sourceFile.startsWith(it.toPath().resolve(sourceRootType.dir)) }?.name?.let { src ->
                                GenerateProject(project, setOf(sourceFile), src)
                            }
                    })
                }
        }

        enum class SourceRootType(val dir: String, val extension: String) {
            JAVA("java", "java"),
            KOTLIN("kotlin", "kt"),
            JAVA_KOTLIN("java", "kt"),
            DTO("dto", "dto")
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as GenerateProject

            if (projectDir != other.projectDir) return false
            if (sourceFiles != other.sourceFiles) return false
            if (src != other.src) return false

            return true
        }

        override fun hashCode(): Int {
            var result = projectDir.hashCode()
            result = 31 * result + sourceFiles.hashCode()
            result = 31 * result + src.hashCode()
            return result
        }
    }

    class Workspace(val project: Project) : Disposable {

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = DelayedExecutionQueue(scope)
        val log = Log(project)
        var init = false
        var isJimmerProject = false
        var isJavaProject = false
        var isKotlinProject = false

        override fun dispose() {
            scope.cancel()
            workspaces.remove(project, this)
            log.dispose()
        }

        fun init(enable: Boolean = true) {
            if (init) return
            if (project.isDumb()) return
            init = true
            scope.launch {
                isJimmerProject = project.isJimmerProject()
                if (!isJimmerProject) {
                    return@launch
                }
                val projects = project.readActionSmartCoroutine { project.findProjects() }
                log.info("Project ${project.name} is initializing")
                isJavaProject = project.isJavaProject()
                isKotlinProject = project.isKotlinProject()

                if (enable) {
                    if (isJavaProject) sourcesProcessJava(
                        GenerateProject.generate(projects, GenerateProject.SourceRootType.JAVA)
                    )
                    if (isKotlinProject) sourcesProcessKotlin(
                        GenerateProject.generate(projects, listOf(GenerateProject.SourceRootType.KOTLIN,
                            GenerateProject.SourceRootType.JAVA_KOTLIN))
                    )
                    dtoProcess(GenerateProject.generate(projects, GenerateProject.SourceRootType.DTO))
                }
                log.info("Project ${project.name} is initialized")
                CommonImmutableTypeCache.getInstance(project).initialize()
            }
        }

        fun initialize() {
            reset()
            init()
        }

        fun reset() {
            init = false
        }

        private fun getGeneratedDir(projectDir: Path, src: String, backend: Backend): Path? {
            // Android and plain JVM modules may share a single IDEA project.
            val isAndroidProject = listOf("build.gradle.kts", "build.gradle").any { name ->
                val script = projectDir.resolve(name)
                script.isRegularFile() && script.readText().contains("android {")
            }
            if (backend == Backend.APT) {
                return if (isMavenProject(projectDir)) {
                    projectDir.resolve(if (src == "test") "target/generated-test-sources/test-annotations" else "target/generated-sources/annotations")
                } else if (isGradleProject(projectDir)) {
                    if (isAndroidProject) {
                        projectDir.resolve("build/generated/ap_generated_sources/debug/out")
                    } else {
                        projectDir.resolve("build/generated/sources/annotationProcessor/java/${src}")
                    }
                } else {
                    null
                }
            } else if (backend == Backend.KSP) {
                return if (isGradleProject(projectDir)) {
                    if (isAndroidProject) {
                        projectDir.resolve("build/generated/ksp/debug/kotlin")
                    } else {
                        projectDir.resolve("build/generated/ksp/${src}/kotlin")
                    }
                } else if (isMavenProject(projectDir)) {
                    projectDir.resolve("target/generated/ksp/${src}/kotlin")
                } else {
                    null
                }
            } else {
                return null
            }
        }

        fun asyncRefreshSources(sources: Iterable<Pair<Source, Path>>) {
            val newFiles = mutableListOf<Path>()
            val upToDateFiles = mutableListOf<String>()
            sources.forEach { (source, basePath) ->
                val path = basePath.resolve(source.packageName.replace(".", "/"))
                    .resolve("${source.fileName}.${source.extensionName}").normalize()
                require(path.startsWith(basePath))
                if (path.toFile().exists()) {
                    val document = ReadAction.compute<Document?, Throwable> {
                        val virtualFile = LocalFileSystem.getInstance().findFileByPath(path.toString())
                        if (virtualFile != null) {
                            FileDocumentManager.getInstance().getDocument(virtualFile)
                        } else {
                            null
                        }
                    }
                    if (document == null) {
                        return@forEach
                    } else if (document.text != source.content) {
                        WriteCommandAction.runWriteCommandAction(project) {
                            document.setText(source.content)
                            PsiDocumentManager.getInstance(project).commitDocument(document)
                        }
                    } else {
                        upToDateFiles.add(path.fileName.toString())
                    }
                } else {
                    path.createParentDirectories()
                    path.writeText(source.content)
                    newFiles.add(path)
                }
            }
            if (upToDateFiles.isNotEmpty()) {
                log.info("Refreshed ${upToDateFiles.joinToString(", ") { "$it (UP-TO-DATE)" }}")
            }
            asyncRefresh(files = newFiles)
        }

        fun asyncRefresh(files: List<Path>) {
            files.isEmpty() && return
            project.runWhenSmart {
                scope.launch(Dispatchers.IO) {
                    VfsUtil.markDirtyAndRefresh(true, true, true, *files.map { it.toFile() }.toTypedArray())
                }
                invokeLater {
                    log.info("Refreshed ${files.joinToString(", ") { it.name }}")
                }
            }
        }

        suspend fun sourcesProcessJava(projects: Set<GenerateProject>) = process(projects, Backend.APT)
        suspend fun sourcesProcessKotlin(projects: Set<GenerateProject>) = process(projects, Backend.KSP)
        suspend fun dtoProcess(projects: Set<GenerateProject>, name: String? = null) = process(projects, null, name)

        private data class Batch(
            val target: CompilerTarget,
            val inputs: Map<Path, Long>,
            val outputs: List<Source>
        )

        private fun input(path: Path) = path.toFile().toVirtualFile()?.findPsiFile(project)

        // Resolve one target per source set, including DTO directories outside the source roots.
        private suspend fun process(projects: Set<GenerateProject>, backend: Backend?, name: String? = null) {
            withBackgroundProgress(project, "Processing Jimmer ${backend ?: "DTO"}") {
                for ((dir, files, src) in projects) {
                    if (files.isEmpty()) continue
                    val first = files.first()
                    val batch = project.readActionSmartCoroutine {
                        project.compilers().use(first, backend) { target, adapter ->
                            val stamps = files.associateWith { input(it)?.modificationStamp ?: return@use null }
                            val outputs = if (backend != null) adapter.generate(target, files) else files.flatMap { path ->
                                val result = adapter.dto(target, path, checkNotNull(input(path)).text, name, false)
                                result.diagnostic?.let { error("$path:${it.line + 1}: ${it.message}") }
                                result.sources
                            }
                            Batch(target, stamps, outputs)
                        }
                    } ?: continue
                    if (batch.outputs.isEmpty()) continue
                    val output = withContext(Dispatchers.IO) {
                        getGeneratedDir(dir, src, batch.target.backend)
                    } ?: continue
                    val job = currentCoroutineContext().job
                    withContext(Dispatchers.EDT) {
                        if (!job.isActive || project.isDisposed || project.isDumb()) return@withContext
                        // Reject stale results after an edit or a build model change, including manual actions.
                        if (batch.inputs.any { (p, stamp) -> input(p)?.modificationStamp != stamp }) return@withContext
                        if (com.intellij.openapi.compiler.CompilerManager.getInstance(project).isCompilationActive) return@withContext
                        project.compilers().use(first, backend) { current, _ ->
                            if (batch.target == current) asyncRefreshSources(batch.outputs.map { it to output })
                        }
                    }
                }
            }
        }
    }
}
