package cn.enaium.jimmer.buddy.compiler.impl

import cn.enaium.jimmer.buddy.utility.*
import org.babyfish.jimmer.sql.IdView
import org.babyfish.jimmer.sql.ManyToMany
import org.babyfish.jimmer.sql.ManyToManyView

fun org.babyfish.jimmer.ksp.immutable.meta.ImmutableType.toCommonImmutableType(
    memo: MutableMap<String, CommonImmutableType> = mutableMapOf()
): CommonImmutableType {
    val qn = this.qualifiedName
    memo[qn]?.let { return it }
    val superTypes = this.superTypes.map { it.toCommonImmutableType(memo) }
    val type = CommonImmutableType(
        name = this.name,
        qualifiedName = this.qualifiedName,
        superTypes = superTypes,
        props = mutableListOf(),
        declaredProps = mutableListOf(),
        isEmbedded = this.isEmbeddable
    )
    memo[qn] = type
    type.props.addAll(this.properties.map { (_, prop) -> prop.toCommonImmutableProp(type, memo) })
    type.declaredProps.addAll(this.declaredProperties.map { (_, prop) -> prop.toCommonImmutableProp(type, memo) })
    return type
}

fun org.babyfish.jimmer.ksp.immutable.meta.ImmutableProp.toCommonImmutableProp(
    declaringType: CommonImmutableType,
    memo: MutableMap<String, CommonImmutableType> = mutableMapOf()
): CommonImmutableProp {
    return CommonImmutableProp(
        name = name,
        declaringType = declaringType,
        targetType = targetType?.toCommonImmutableType(memo),
        typeName = typeName().toString(),
        simpleTypeName = typeName().simplify(),
        isId = isId,
        isKey = isKey,
        isEmbedded = isEmbedded,
        isAssociation = isAssociation(true),
        isList = isList,
        isTransient = isTransient,
        isFormula = isFormula,
        hasTransientResolver = hasTransientResolver(),
        isRecursive = isRecursive,
        isIdView = annotation(IdView::class) != null,
        isManyToMany = annotation(ManyToMany::class) != null,
        isManyToManyView = annotation(ManyToManyView::class) != null,
        isLogicalDeleted = isLogicalDeleted,
        isNullable = isNullable,
        isExcludedFromAllScalars = isExcludedFromAllScalars,
    )
}
