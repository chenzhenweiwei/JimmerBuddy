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

package cn.enaium.jimmer.buddy.extensions.gradle.ksp

import org.gradle.api.Project
import org.jetbrains.plugins.gradle.tooling.AbstractModelBuilderService
import org.jetbrains.plugins.gradle.tooling.ErrorMessageBuilder
import org.jetbrains.plugins.gradle.tooling.ModelBuilderContext
import kotlin.reflect.KProperty1

/**
 * @author Enaium
 */
class KspModelBuilderImpl : AbstractModelBuilderService() {
    override fun buildAll(
        modelName: String,
        project: Project,
        context: ModelBuilderContext
    ): Any? {
        val ksp = project.extensions.findByName("ksp")
        val arguments = ksp?.let {
            (it::class.members.find { p -> p.name == "arguments" } as? KProperty1<Any, *>)?.get(it)
        } as? Map<String, String> ?: emptyMap()

        // Import only Jimmer artifacts from actual processor configurations.
        // Declaration buckets such as ksp are not necessarily resolvable.
        val processors = mutableMapOf<String, List<String>>()
        for (configuration in project.configurations) {
            val name = configuration.name
            if (!configuration.isCanBeResolved) continue
            if (!name.endsWith("annotationProcessor", true) &&
                !(name.startsWith("ksp") && name.endsWith("ProcessorClasspath"))) continue
            if (configuration.allDependencies.none { it.group == "org.babyfish.jimmer" }) continue
            val artifacts = configuration.incoming.artifactView {
                it.isLenient = true
                it.componentFilter { id ->
                    id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                        id.group == "org.babyfish.jimmer"
                }
            }.files.files
            if (artifacts.isNotEmpty()) processors[name] = artifacts.map { it.absolutePath }
        }
        if (ksp == null && processors.isEmpty()) return null
        return KspModelImpl(arguments, processors)
    }

    override fun canBuild(modelName: String): Boolean {
        return modelName == KspModel::class.java.name
    }

    override fun getErrorMessageBuilder(
        project: Project,
        e: Exception
    ): ErrorMessageBuilder {
        return ErrorMessageBuilder.create(project, e, "JimmerBuddy")
            .withDescription("Unable to build ksp configuration")
    }
}