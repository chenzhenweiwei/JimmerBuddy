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

package cn.enaium.jimmer.buddy.utility

import cn.enaium.jimmer.buddy.extensions.dto.completion.getTrace
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiDtoFragment
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiExportStatement
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiImportStatement
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiQualifiedName
import cn.enaium.jimmer.buddy.compiler.*
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.uast.UClass
import org.jetbrains.uast.toUElementOfType
import java.util.concurrent.ConcurrentHashMap

/**
 * @author Enaium
 */
class CommonImmutableType(
    val name: String,
    val qualifiedName: String,
    val superTypes: List<CommonImmutableType>,
    val props: MutableList<CommonImmutableProp>,
    val declaredProps: MutableList<CommonImmutableProp>,
    val isEmbedded: Boolean,
) {
    override fun toString(): String = name
}

data class CommonImmutableProp(
    val name: String,
    val declaringType: CommonImmutableType,
    val targetType: CommonImmutableType?,
    val typeName: String,
    val simpleTypeName: String,
    val isId: Boolean,
    val isKey: Boolean,
    val isEmbedded: Boolean,
    val isAssociation: Boolean,
    val isList: Boolean,
    val isTransient: Boolean,
    val isFormula: Boolean,
    val hasTransientResolver: Boolean,
    val isRecursive: Boolean,
    val isIdView: Boolean,
    val isManyToMany: Boolean,
    val isManyToManyView: Boolean,
    val isLogicalDeleted: Boolean,
    val isNullable: Boolean,
    val isExcludedFromAllScalars: Boolean,
) {
    companion object {
        fun CommonImmutableProp.type(): PropType {
            return if (isId) PropType.ID
            else if (isKey) PropType.KEY
            else if (isEmbedded) PropType.EMBEDDED
            else if (isFormula) PropType.FORMULA
            else if (isTransient) {
                if (hasTransientResolver) PropType.CALCULATION else PropType.TRANSIENT
            } else if (isRecursive) PropType.RECURSIVE
            else if (isAssociation) PropType.ASSOCIATION
            else if (isList) PropType.LIST
            else if (isLogicalDeleted) PropType.LOGICAL_DELETED
            else if (isNullable) PropType.NULLABLE
            else PropType.PROPERTY
        }

        fun CommonImmutableProp.isAutoScalar(): Boolean {
            return !isFormula &&
                    !isTransient &&
                    !isIdView &&
                    !isManyToManyView &&
                    !isList &&
                    !isAssociation &&
                    !isLogicalDeleted &&
                    !isExcludedFromAllScalars
        }

        fun CommonImmutableProp.isComputed(): Boolean {
            return isFormula || isTransient
        }
    }

    override fun toString(): String = name
}

enum class PropType(val description: String) {
    ID("Id"),
    KEY("Key"),
    EMBEDDED("Embedded"),
    FORMULA("Formula"),
    CALCULATION("Calculation"),
    TRANSIENT("Transient"),
    RECURSIVE("Recursive"),
    ASSOCIATION("Association"),
    LIST("List"),
    LOGICAL_DELETED("LogicalDeleted"),
    NULLABLE("Nullable"),
    PROPERTY("Property")
}

@Service(Service.Level.PROJECT)
class CommonImmutableTypeCache(val project: Project) {
    private data class Key(val target: CompilerTarget, val name: String)
    private val cache = ConcurrentHashMap<Key, CommonImmutableType>()
    private var initialized = false

    fun get(qualifiedName: String, origin: PsiElement? = null): CommonImmutableType? {
        val file = origin?.containingFile?.originalFile?.virtualFile
            ?: project.findKtClass(qualifiedName)?.containingFile?.virtualFile
            ?: project.findPsiClass(qualifiedName)?.navigationElement?.containingFile?.virtualFile
            ?: return null
        if (!file.isInLocalFileSystem) return null
        val backend = when (file.extension) {
            "java" -> Backend.APT
            "kt" -> Backend.KSP
            else -> null
        }
        return project.compilers().use(file.toNioPath(), backend) { target, adapter ->
            val key = Key(target, qualifiedName)
            cache[key] ?: adapter.metadata(target, qualifiedName)?.also { cache[key] = it }
        }
    }

    fun getAll(): Collection<CommonImmutableType> = cache.values

    @Synchronized
    fun initialize() {
        if (initialized) return
        initialized = true
        project.messageBus.connect(project).subscribe(com.intellij.ProjectTopics.PROJECT_ROOTS,
            object : com.intellij.openapi.roots.ModuleRootListener {
                override fun rootsChanged(event: com.intellij.openapi.roots.ModuleRootEvent) = cache.clear()
            })
        PsiManager.getInstance(project).addPsiTreeChangeListener(object : com.intellij.psi.PsiTreeChangeAdapter() {
            override fun childrenChanged(event: com.intellij.psi.PsiTreeChangeEvent) = invalidate(event)
            override fun childAdded(event: com.intellij.psi.PsiTreeChangeEvent) = invalidate(event)
            override fun childRemoved(event: com.intellij.psi.PsiTreeChangeEvent) = invalidate(event)
            override fun childReplaced(event: com.intellij.psi.PsiTreeChangeEvent) = invalidate(event)

            // A change can invalidate an association in another cached type as well.
            private fun invalidate(event: com.intellij.psi.PsiTreeChangeEvent) {
                if (event.file?.virtualFile?.extension in setOf("java", "kt")) cache.clear()
            }
        }, project)
    }

    companion object {
        fun getInstance(project: Project): CommonImmutableTypeCache =
            project.getService(CommonImmutableTypeCache::class.java)
    }
}

fun findCurrentImmutableType(element: PsiElement): CommonImmutableType? {
    val project = element.project
    val trace = element.parent?.let { getTrace(it) } ?: emptyList()
    val typeName = resolveTypeName(element) ?: return null

    val cache = CommonImmutableTypeCache.getInstance(project)
    var currentImmutable = cache.get(typeName, element) ?: return null

    trace.forEach { trace ->
        if (trace.firstOrNull()?.isUpperCase() == true) {
            currentImmutable.psi(project)?.toUElementOfType<UClass>()?.javaPsi?.also { psi ->
                ClassInheritorsSearch.search(psi, element.project.allScope(), false).find { it.name == trace }
                    ?.also {
                        when (val nav = it.navigationElement) {
                            is PsiClass -> {
                                nav.qualifiedName?.let { qn -> cache.get(qn, element) }?.also {
                                    currentImmutable = it
                                }
                            }

                            is KtClass -> {
                                nav.fqName?.asString()?.let { qn -> cache.get(qn, element) }?.also {
                                    currentImmutable = it
                                }
                            }

                            else -> {}
                        }
                    }
            }
        } else {
            currentImmutable.props.find { it.name == trace }?.targetType?.also {
                currentImmutable = it
            }
        }
    }
    return currentImmutable
}

private fun resolveTypeName(element: PsiElement): String? {
    val fragment = PsiTreeUtil.getParentOfType(element, DtoPsiDtoFragment::class.java)
    if (fragment != null) {
        val forQualifiedName = fragment.qualifiedName?.text ?: return PsiTreeUtil.findChildOfType(
            element.containingFile, DtoPsiExportStatement::class.java
        )?.let { PsiTreeUtil.findChildOfType(it, DtoPsiQualifiedName::class.java) }?.text
        if (forQualifiedName.contains(".")) {
            return forQualifiedName
        }
        val file = element.containingFile
        val importStatements = PsiTreeUtil.getChildrenOfType(file, DtoPsiImportStatement::class.java) ?: return null
        for (importStatement in importStatements) {
            val importQName = importStatement.qualifiedName.name()
            if (importStatement.importedTypeList.isEmpty()) {
                if (importQName.substringAfterLast(".") == forQualifiedName) {
                    return importQName
                }
            }
        }
        return null
    }
    return PsiTreeUtil.findChildOfType(element.containingFile, DtoPsiExportStatement::class.java)
        ?.let { PsiTreeUtil.findChildOfType(it, DtoPsiQualifiedName::class.java) }?.text
}

fun CommonImmutableType.psi(project: Project): PsiElement? {
    val psiClass = JavaPsiFacade.getInstance(project).findClass(qualifiedName, project.allScope())
    val ktClass = KotlinFullClassNameIndex[qualifiedName, project, project.allScope()].firstOrNull() as? KtClass
    return ktClass ?: psiClass
}

fun CommonImmutableProp.psi(project: Project): PsiElement? {
    val psiClass = JavaPsiFacade.getInstance(project).findClass(declaringType.qualifiedName, project.allScope())
    val ktClass =
        KotlinFullClassNameIndex[declaringType.qualifiedName, project, project.allScope()].firstOrNull() as? KtClass
    return ktClass?.getProperties()?.find { it.name == name } ?: psiClass?.methods?.find { it.name == name }
}
