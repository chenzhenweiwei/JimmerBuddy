import org.jetbrains.grammarkit.tasks.GenerateLexerTask
import org.jetbrains.grammarkit.tasks.GenerateParserTask
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    java
    id("intellij-platform")
    alias(libs.plugins.grammar)
}
group = "cn.enaium"
version = "${property("version")}"

// core 是共享库而非插件分发模块（无 plugin.xml），
// 无需启动 IDE 实例收集可搜索选项，禁用可避免 prepareJarSearchableOptions 解析 plugin.xml 失败
intellijPlatform {
    buildSearchableOptions = false
}

dependencies {
    implementation(libs.jimmer.core)
    implementation(libs.jimmer.apt)
    implementation(libs.jimmer.ksp)
    implementation(libs.jimmer.sql)
    implementation(libs.jimmer.dto.compiler)
    implementation(libs.jimmer.spring.boot.starter) {
        exclude(module = "*")
    }
    api(libs.symbol.processing.api)
    implementation(libs.byte.buddy)
    implementation(libs.kotlinpoet)
    implementation(libs.javapoet)
    implementation(libs.h2)
    implementation(libs.jackson)
    implementation(libs.jspecify)
    implementation(project(":gradle-tooling-extension"))
}

sourceSets {
    main {
        java.srcDir("src/main/gen")
    }
}

tasks {
    generateLexer {
        sourceFile.set(file("src/main/grammars/DtoLexer.flex"))
        targetOutputDir.set(file("src/main/gen/cn/enaium/jimmer/buddy/extensions/dto/lexer"))
        purgeOldFiles.set(true)
    }

    generateParser {
        sourceFile.set(file("src/main/grammars/DtoParser.bnf"))
        targetRootOutputDir.set(file("src/main/gen"))
        pathToParser.set("cn/enaium/jimmer/buddy/extensions/dto/parser/DtoParser.java")
        pathToPsiRoot.set("cn/enaium/jimmer/buddy/extensions/dto/psi")
        purgeOldFiles.set(true)
    }

    withType<KotlinCompile> {
        dependsOn(generateLexer, generateParser)
    }
}