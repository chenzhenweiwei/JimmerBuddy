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

package cn.enaium.jimmer.buddy.extensions.index

import cn.enaium.jimmer.buddy.JimmerBuddy
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.util.indexing.*
import com.intellij.util.io.DataExternalizer
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.KeyDescriptor
import org.jetbrains.kotlin.idea.KotlinFileType
import java.io.DataInput
import java.io.DataOutput

/**
 * @author Enaium
 */
class ClassKindIndex : FileBasedIndexExtension<String, ClassKindIndex.Kind>() {

    val errorFamilyAnnotationRegex =
        Regex("^@(?:org\\.babyfish\\.jimmer\\.errro\\.)?ErrorFamily\\b", setOf(RegexOption.MULTILINE))

    // Jimmer entity annotations. The fully-qualified forms are unambiguous, but the
    // simple names @Entity / @Immutable must be validated against the file imports:
    // other libraries reuse them (e.g. oshi's oshi.annotation.concurrent.Immutable),
    // and without the import check every interface annotated by such a foreign
    // annotation would be misclassified as a Jimmer immutable and leak into the
    // Immutables tool window and DTO completion.
    private val qualifiedImmutableAnnotationRegex =
        Regex("@org\\.babyfish\\.jimmer\\.(?:sql\\.Entity|annotation\\.Immutable)\\b")
    private val simpleImmutableAnnotationRegex =
        Regex("(?m)^[^\\S\\n]*@(Entity|Immutable)\\b")

    // Matches an import of the given FQN; Kotlin imports end without a semicolon,
    // Java ones with. Alias imports (`as`) are deliberately not supported.
    private fun imported(fqn: String) =
        Regex("(?m)^[^\\S\\n]*import\\s+${Regex.escape(fqn)}\\s*;?\\s*$")

    private fun hasJimmerImmutableAnnotation(text: CharSequence): Boolean {
        if (qualifiedImmutableAnnotationRegex.containsMatchIn(text)) {
            return true
        }
        val entityImported =
            imported("org.babyfish.jimmer.sql.Entity").containsMatchIn(text) ||
                    imported("org.babyfish.jimmer.sql.*").containsMatchIn(text)
        val immutableImported =
            imported("org.babyfish.jimmer.annotation.Immutable").containsMatchIn(text) ||
                    imported("org.babyfish.jimmer.annotation.*").containsMatchIn(text)
        if (!entityImported && !immutableImported) {
            return false
        }
        return simpleImmutableAnnotationRegex.findAll(text).any {
            (it.groupValues[1] == "Entity" && entityImported) ||
                    (it.groupValues[1] == "Immutable" && immutableImported)
        }
    }

    val javaPackageRegex = Regex("""(?m)^[^\S\n]*package\s+([\w.]+)\s*;""")
    val javaDeclarationRegex = Regex(
        """(?m)^[^\S\n]*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed|strictfp)\s+)*(@?interface|class|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)"""
    )

    val ktPackageRegex = Regex("""(?m)^[^\S\n]*package\s+([\w.]+)""")
    val ktDeclarationRegex = Regex(
        """(?m)^[^\S\n]*((?:(?:public|protected|private|internal|actual|expect|open|abstract|sealed|final|annotation|fun|data|value|enum)\s+)*)(class|interface)\s+([A-Za-z_][A-Za-z0-9_]*)"""
    )

    override fun getName(): ID<String, Kind> {
        return JimmerBuddy.Indexes.CLASS_KIND
    }

    override fun getInputFilter(): FileBasedIndex.InputFilter {
        return DefaultFileTypeSpecificInputFilter(JavaFileType.INSTANCE, KotlinFileType.INSTANCE)
    }

    override fun dependsOnFileContent(): Boolean {
        return true
    }

    override fun getIndexer(): DataIndexer<String, Kind, FileContent> {
        return DataIndexer<String, Kind, FileContent> { file ->
            // Text-only analysis on purpose: building the PSI here (file.psiFile)
            // resolves references and reads stub index data, which is forbidden
            // while indexing ("should not rely on non-indexed file data")
            val text = file.contentAsText
            when (file.fileType) {
                JavaFileType.INSTANCE -> {
                    val packageName = javaPackageRegex.find(text)?.groupValues?.get(1)
                    javaDeclarationRegex.findAll(text).mapNotNull { match ->
                        val (keyword, name) = match.destructured
                        val qualifiedName = packageName?.let { "$it.$name" } ?: name
                        when (keyword) {
                            "@interface" -> qualifiedName to Kind.ANNOTATION
                            "enum" -> qualifiedName to if (text.contains(errorFamilyAnnotationRegex)) {
                                Kind.ERROR_FAMILY
                            } else {
                                Kind.ENUM
                            }

                            "interface" -> qualifiedName to if (hasJimmerImmutableAnnotation(text)) {
                                Kind.IMMUTABLE
                            } else {
                                Kind.INTERFACE
                            }

                            else -> null
                        }
                    }.toList().associate { it }
                }

                KotlinFileType.INSTANCE -> {
                    val packageName = ktPackageRegex.find(text)?.groupValues?.get(1)
                    ktDeclarationRegex.findAll(text).mapNotNull { match ->
                        val modifiers = match.groupValues[1].trim().split(Regex("\\s+"))
                        val keyword = match.groupValues[2]
                        val name = match.groupValues[3]
                        val qualifiedName = packageName?.let { "$it.$name" } ?: name
                        when {
                            "annotation" in modifiers -> qualifiedName to Kind.ANNOTATION
                            "enum" in modifiers -> qualifiedName to if (text.contains(errorFamilyAnnotationRegex)) {
                                Kind.ERROR_FAMILY
                            } else {
                                Kind.ENUM
                            }

                            keyword == "interface" -> qualifiedName to if (hasJimmerImmutableAnnotation(text)) {
                                Kind.IMMUTABLE
                            } else {
                                Kind.INTERFACE
                            }

                            else -> null
                        }
                    }.toList().associate { it }
                }

                else -> {
                    emptyMap()
                }
            }
        }
    }

    override fun getKeyDescriptor(): KeyDescriptor<String> {
        return EnumeratorStringDescriptor()
    }

    override fun getValueExternalizer(): DataExternalizer<Kind> {
        return KindExternalizer
    }

    object KindExternalizer : DataExternalizer<Kind> {
        override fun save(
            output: DataOutput,
            kind: Kind
        ) {
            output.writeByte(kind.value.toInt())
        }

        override fun read(input: DataInput): Kind {
            val value = input.readByte().toUByte()
            return Kind.entries.find { it.value == value }
                ?: throw IllegalArgumentException("unknown kind")
        }
    }

    override fun getVersion(): Int {
        // Bumped with the import-validated annotation matching: stale entries
        // from the old simple-name-only matching (e.g. oshi interfaces) must be
        // rebuilt, not reused
        return 2
    }

    enum class Kind(val value: UByte) {
        ANNOTATION(0u),
        ENUM(1u),
        INTERFACE(2u),
        IMMUTABLE(3u),
        ERROR_FAMILY(4u)
    }
}