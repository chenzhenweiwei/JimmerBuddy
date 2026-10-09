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

package cn.enaium.jimmer.buddy.extensions.insight

import cn.enaium.jimmer.buddy.JimmerBuddy
import cn.enaium.jimmer.buddy.extensions.dto.index.DtoTypeIndex
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiDtoType
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiFile
import cn.enaium.jimmer.buddy.utility.DTO_TYPE
import cn.enaium.jimmer.buddy.utility.findProjectDir
import com.intellij.codeInsight.daemon.RelatedItemLineMarkerInfo
import com.intellij.codeInsight.daemon.RelatedItemLineMarkerProvider
import com.intellij.codeInsight.navigation.NavigationGutterIconBuilder
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.util.PsiTreeUtil
import org.babyfish.jimmer.internal.GeneratedBy
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.core.util.toVirtualFile
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.uast.UClass
import org.jetbrains.uast.toUElementOfType

/**
 * Adds a gutter icon on classes generated from a `.dto` file (APT `DtoGenerator` / KSP `DtoGenerator`),
 * navigating back to the matching type declaration in the source `.dto` file.
 * This mirrors the forward marker of `DtoLineMarkerProvider` (`.dto` type -> generated class).
 *
 * @author Enaium
 */
class GeneratedByLineMarkerProvider : RelatedItemLineMarkerProvider() {
    override fun collectNavigationMarkers(
        element: PsiElement,
        result: MutableCollection<in RelatedItemLineMarkerInfo<*>>,
    ) {
        // Cheap filter first: only class declarations can carry @GeneratedBy,
        // every other element must not pay for the UAST conversion below.
        if (element !is PsiClass && element !is KtClass) return

        val uClass = element.toUElementOfType<UClass>() ?: return
        val generatedBy =
            uClass.uAnnotations.find { it.qualifiedName == GeneratedBy::class.qualifiedName } ?: return

        // Only top-level DTO classes carry the "file" attribute pointing at the source `.dto` file.
        // Nested TargetOf_* types get a bare @GeneratedBy and immutable byproducts (Draft/Props/…)
        // use the "type" attribute instead, so both are excluded here on purpose.
        val file = generatedBy.findAttributeValue("file")?.evaluate()?.toString() ?: return
        val className = uClass.name ?: return

        val targets = findDtoTypeTargets(element, className, file)
        if (targets.isEmpty()) return

        (element as? PsiNameIdentifierOwner)?.identifyingElement?.also {
            result.add(
                NavigationGutterIconBuilder.create(JimmerBuddy.Icons.Nodes.DTO_TYPE)
                    .setTargets(targets)
                    .setTooltipText("Go to DTO file")
                    .createLineMarkerInfo(it)
            )
        }
    }

    /**
     * Resolve the `.dto` type declaration(s) a generated class was created from.
     *
     * Primary path resolves the relative path recorded by the jimmer compiler in
     * `@GeneratedBy(file = "<module>/relative/path/Xxx.dto")` against the module directory.
     * The recorded path can go stale when the `.dto` file was moved or renamed without
     * regeneration, so a fallback looks the type up by its simple name in [DtoTypeIndex]
     * (multiple matches simply open the chooser popup of the gutter icon).
     */
    private fun findDtoTypeTargets(element: PsiElement, className: String, file: String): List<PsiElement> {
        val project = element.project

        val dtoType = runCatching {
            // Generated files always live in the local file system, but containingFile can be
            // a light file without a virtual file, in which case path resolution is impossible.
            val virtualFile = element.containingFile.virtualFile ?: return@runCatching null
            val projectDir = findProjectDir(virtualFile.toNioPath()) ?: return@runCatching null
            val dtoPsiFile = projectDir.resolve(file.substringAfter("/")).toFile().toVirtualFile()
                ?.let { PsiManager.getInstance(project).findFile(it) } as? DtoPsiFile
                ?: return@runCatching null
            PsiTreeUtil.findChildrenOfType(dtoPsiFile, DtoPsiDtoType::class.java)
                .find { it.identifier.text == className }
        }.getOrNull()
        if (dtoType != null) {
            return listOf(dtoType.identifier)
        }

        return StubIndex.getElements(DtoTypeIndex.KEY, className, project, project.allScope(), DtoPsiDtoType::class.java)
            .mapNotNull { it.identifier }
            .toList()
    }
}
