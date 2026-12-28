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

package cn.enaium.jimmer.buddy.extensions.dto.inspection

import cn.enaium.jimmer.buddy.compiler.compilers
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.*

class DtoInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                val path = file.virtualFile?.toNioPath() ?: return
                val document = PsiDocumentManager.getInstance(file.project).getDocument(file) ?: return
                // Only source diagnostics belong in the editor. Runtime failures go to the plugin log.
                val diagnostic = file.project.compilers().use(path) { target, adapter ->
                    adapter.dto(target, path, file.text, null, true).diagnostic
                } ?: return
                if (diagnostic.line !in 0 until document.lineCount) return
                val offset = document.getLineStartOffset(diagnostic.line) + diagnostic.column
                if (offset !in 0 until file.textLength) return
                file.findElementAt(offset)?.let { holder.registerProblem(it, diagnostic.message) }
            }
        }
}
