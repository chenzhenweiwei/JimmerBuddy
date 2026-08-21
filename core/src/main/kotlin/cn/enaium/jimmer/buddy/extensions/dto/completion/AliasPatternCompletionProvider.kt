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

package cn.enaium.jimmer.buddy.extensions.dto.completion

import cn.enaium.jimmer.buddy.JimmerBuddy
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoPsiAliasPattern
import cn.enaium.jimmer.buddy.extensions.dto.psi.DtoTypes
import cn.enaium.jimmer.buddy.utility.CommonImmutableProp.Companion.type
import cn.enaium.jimmer.buddy.utility.PROP
import cn.enaium.jimmer.buddy.utility.findCurrentImmutableType
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.util.ProcessingContext

/**
 * @author Enaium
 */
object AliasPatternCompletionProvider : CompletionProvider<CompletionParameters>() {

    override fun addCompletions(
        parameters: CompletionParameters,
        context: ProcessingContext,
        result: CompletionResultSet
    ) {
        val element = parameters.position
        val aliasPattern = element.parent as? DtoPsiAliasPattern ?: return

        // The pattern "as(^ -> pfx)" has two identifier slots split by the arrow:
        // before the arrow the original fragment (or the ^/$ mode symbol) is expected,
        // after the arrow the replacement fragment is expected.
        val afterArrow = aliasPattern.node.getChildren(null).any {
            it.elementType == DtoTypes.ARROW && it.startOffset < element.node.startOffset
        }

        if (!afterArrow) {
            // ^ prefixes every mapped prop name (name -> pfxName),
            // $ suffixes it (name -> nameSfx)
            result.addElement(
                LookupElementBuilder.create("^")
                    .withIcon(AllIcons.Nodes.Template)
                    .withTypeText("Prefix mode")
            )
            result.addElement(
                LookupElementBuilder.create("$")
                    .withIcon(AllIcons.Nodes.Template)
                    .withTypeText("Suffix mode")
            )
        }

        // Both slots are usually derived from the props of the current immutable type:
        // before the arrow the replaced fragment is part of a prop name, so offer the
        // full names as candidates; after the arrow keep them as naming hints
        findCurrentImmutableType(element)?.props?.forEach { prop ->
            result.addElement(
                LookupElementBuilder.create(prop.name)
                    .withIcon(JimmerBuddy.Icons.PROP)
                    .withTypeText(prop.type().description)
            )
        }
    }
}
