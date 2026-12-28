package cn.enaium.jimmer.buddy.compiler.impl

import cn.enaium.jimmer.buddy.compiler.CompilerTarget
import cn.enaium.jimmer.buddy.utility.*
import com.google.devtools.ksp.getClassDeclarationByName
import com.google.devtools.ksp.processing.Resolver
import org.babyfish.jimmer.dto.compiler.Anno.EnumValue
import org.babyfish.jimmer.dto.compiler.DtoFile
import org.babyfish.jimmer.dto.compiler.DtoModifier
import org.babyfish.jimmer.ksp.Context
import org.babyfish.jimmer.ksp.KspDtoCompiler
import org.babyfish.jimmer.ksp.client.DocMetadata
import org.babyfish.jimmer.ksp.dto.DtoGenerator
import org.babyfish.jimmer.ksp.error.ErrorProcessor
import org.babyfish.jimmer.ksp.immutable.ImmutableProcessor
import org.babyfish.jimmer.ksp.tuple.TypedTupleProcessor
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.psiUtil.getChildOfType
import java.nio.file.Path

class KspAdapter : Bridge() {
    // Both signatures have arity three. The second parameter decides which API is present.
    private val compiler by lazy {
        val type = KspDtoCompiler::class.java
        try {
            type.getConstructor(DtoFile::class.java, Context::class.java, DtoModifier::class.java)
        } catch (_: NoSuchMethodException) {
            type.getConstructor(DtoFile::class.java, Resolver::class.java, DtoModifier::class.java)
        }
    }

    override fun metadata(target: CompilerTarget, name: String) = target.scoped {
        val type = compilerKtClass(name)?.takeIf { it.isImmutable() } ?: return@scoped null
        val (resolver, env) = ktClassesToKsp(setOf(type), target.options)
        val ctx = Context(resolver, env)
        val immutable = ctx.typeOf(resolver.getClassDeclarationByName(name) ?: return@scoped null)
        ctx.resolve()
        immutable.toCommonImmutableType()
    }

    override fun generate(target: CompilerTarget, files: Set<Path>) = target.scoped {
        val classes = files.mapNotNull {
            it.toFile().toPsiFile(this)?.getChildOfType<KtClass>()?.takeIf { type -> type.hasJimmerAnnotation() }
        }.toSet()
        if (classes.isEmpty()) return@scoped emptyList()
        val (resolver, env, sources) = ktClassesToKsp(classes, target.options)
        val ctx = Context(resolver, env)
        val option = KspOptions(env)
        ImmutableProcessor(ctx, option.isModuleRequired, option.excludedUserAnnotationPrefixes).process()
        ErrorProcessor(ctx, option.checkedException).process()
        TypedTupleProcessor(ctx, emptyList()).process()
        sources
    }

    override fun compile(target: CompilerTarget, file: DtoFile, name: String?, inspect: Boolean): List<Source> {
        val (resolver, env, sources) = target.module.project.ktClassesToKsp(emptySet(), target.options)
        val ctx = Context(resolver, env)
        val option = KspOptions(env)
        val input = if (compiler.parameterTypes[1] == Context::class.java) ctx else resolver
        val instance = compiler.newInstance(file, input, option.defaultNullableInputModifier)
        val declaration = resolver.getClassDeclarationByName(instance.sourceTypeName)
            ?: error("Missing entity ${instance.sourceTypeName}")
        val immutable = ctx.typeOf(declaration)
        ctx.resolve()
        val types = instance.compile(immutable)
        if (!inspect) types.filter { name == null || it.name == name }.forEach { dto ->
            val annotation = dto.annotations.firstOrNull { it.qualifiedName == "org.babyfish.jimmer.kt.dto.KotlinDto" }
            val mutable = when ((annotation?.valueMap?.get("immutability") as? EnumValue)?.constant) {
                "MUTABLE" -> true
                "IMMUTABLE" -> false
                else -> option.mutable
            }
            DtoGenerator(ctx, DocMetadata(ctx), mutable, dto, env.codeGenerator).generate(emptyList())
        }
        return sources
    }
}
