package cn.enaium.jimmer.buddy.compiler.impl

import cn.enaium.jimmer.buddy.compiler.CompilerTarget
import cn.enaium.jimmer.buddy.utility.*
import com.intellij.psi.PsiClass
import org.babyfish.jimmer.apt.Context
import org.babyfish.jimmer.apt.JimmerProcessor
import org.babyfish.jimmer.apt.client.DocMetadata
import org.babyfish.jimmer.apt.dto.AptDtoCompiler
import org.babyfish.jimmer.apt.dto.DtoGenerator
import org.babyfish.jimmer.apt.entry.EntryProcessor
import org.babyfish.jimmer.apt.error.ErrorProcessor
import org.babyfish.jimmer.apt.immutable.ImmutableProcessor
import org.babyfish.jimmer.apt.tuple.TypedTupleProcessor
import org.babyfish.jimmer.dto.compiler.DtoFile
import org.babyfish.jimmer.dto.compiler.DtoModifier
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.psi.psiUtil.getChildOfType
import java.nio.file.Path
import javax.annotation.processing.ProcessingEnvironment
import javax.annotation.processing.RoundEnvironment
import javax.lang.model.element.Element
import javax.lang.model.element.TypeElement
import javax.lang.model.util.Elements

class AptAdapter : Bridge() {
    // Let the selected processor initialize Context. Its package-private constructor
    // changed several times, including in patch releases.
    override fun metadata(target: CompilerTarget, name: String) = target.scoped {
        val type = compilerJavaClass(name)?.takeIf { it.isImmutable() } ?: return@scoped null
        val pe = psiClassesToApt(setOf(type)).processingEnvironment
        val ctx = AptCalls.initialize(pe, target.options).context
        ctx.getImmutableType(pe.elementUtils.getTypeElement(name))?.toCommonImmutableType()
    }

    override fun generate(target: CompilerTarget, files: Set<Path>) = target.scoped {
        val classes = files.mapNotNull {
            it.toFile().toPsiFile(this)?.getChildOfType<PsiClass>()?.takeIf { type -> type.hasJimmerAnnotation() }
        }.toSet()
        if (classes.isEmpty()) return@scoped emptyList()
        val (pe, roots, sources) = psiClassesToApt(classes)
        val round = object : RoundEnvironment {
            override fun processingOver() = false
            override fun errorRaised() = false
            override fun getRootElements(): Set<Element> = roots
            override fun getElementsAnnotatedWith(a: TypeElement) = roots.filterTo(mutableSetOf<Element>()) {
                it.annotationMirrors.any { mirror -> mirror.annotationType.toString() == a.qualifiedName.toString() }
            }
            override fun getElementsAnnotatedWith(a: Class<out Annotation>) =
                roots.filterTo(mutableSetOf<Element>()) { it.getAnnotation(a) != null }
        }
        AptCalls.generate(pe, target.options, round, classes.mapNotNull { it.qualifiedName }.toSet(),
            classes.filter { it.hasTypedTupleAnnotation() }.mapNotNull { it.qualifiedName }.toSet())
        sources
    }

    override fun compile(target: CompilerTarget, file: DtoFile, name: String?, inspect: Boolean): List<Source> {
        val apt = target.module.project.psiClassesToApt(emptySet())
        AptCalls.dto(apt.processingEnvironment, target.options, file, name, inspect)
        return apt.sources
    }
}

// Keep the processor calls independent of IDEA so they can be exercised with a real javac environment.
object AptCalls {
    private fun field(name: String) = JimmerProcessor::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val context = field("context")
    private val modifier = field("defaultNullableInputModifier")
    private val checked = field("checkedException")
    private val parse by lazy {
        ImmutableProcessor::class.java.getDeclaredMethod("parseImmutableTypes", RoundEnvironment::class.java)
            .apply { isAccessible = true }
    }
    private val generateTypes by lazy {
        ImmutableProcessor::class.java.getDeclaredMethod("generateJimmerTypes", Map::class.java)
            .apply { isAccessible = true }
    }
    private val compiler by lazy {
        val type = AptDtoCompiler::class.java
        try {
            type.getConstructor(DtoFile::class.java, Context::class.java, Elements::class.java, DtoModifier::class.java)
        } catch (_: NoSuchMethodException) {
            type.getConstructor(DtoFile::class.java, Elements::class.java, DtoModifier::class.java)
        }
    }

    data class Options(val context: Context, val modifier: DtoModifier, val checked: Boolean)

    fun initialize(pe: ProcessingEnvironment, options: Map<String, String>): Options {
        val processor = JimmerProcessor()
        processor.init(object : ProcessingEnvironment by pe {
            override fun getOptions() = options + ("jimmer.buddy.ignoreResourceGeneration" to "true")
        })
        return Options(context.get(processor) as Context, modifier.get(processor) as DtoModifier, checked.getBoolean(processor))
    }

    fun generate(pe: ProcessingEnvironment, options: Map<String, String>, round: RoundEnvironment,
                 names: Set<String>, tuples: Set<String>) {
        val option = initialize(pe, options)
        val ctx = option.context
        val processor = ImmutableProcessor(ctx, pe.messager)
        @Suppress("UNCHECKED_CAST")
        val types = parse.invoke(processor, round) as Map<TypeElement, org.babyfish.jimmer.apt.immutable.meta.ImmutableType>
        generateTypes.invoke(processor, types.filterValues { it.qualifiedName in names })
        EntryProcessor(ctx, types.keys).process()
        ErrorProcessor(ctx, option.checked).process(round)
        TypedTupleProcessor(ctx, tuples).process(round)
    }

    fun dto(pe: ProcessingEnvironment, options: Map<String, String>, file: DtoFile, name: String?, inspect: Boolean) {
        val (ctx, modifier) = initialize(pe, options)
        val elements = pe.elementUtils
        val instance = if (compiler.parameterCount == 4) compiler.newInstance(file, ctx, elements, modifier)
            else compiler.newInstance(file, elements, modifier)
        val type = elements.getTypeElement(instance.sourceTypeName) ?: error("Missing entity ${instance.sourceTypeName}")
        val types = instance.compile(ctx.getImmutableType(type))
        if (!inspect) types.filter { name == null || it.name == name }.forEach {
            DtoGenerator(ctx, DocMetadata(ctx), it).generate()
        }
    }
}
