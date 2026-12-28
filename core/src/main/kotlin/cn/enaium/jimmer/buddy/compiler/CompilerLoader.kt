package cn.enaium.jimmer.buddy.compiler

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipInputStream

/**
 * A compiler and its PSI facades must see the same annotation classes. Only the
 * adapter implementation is redefined. IDE, Kotlin, KSP SPI and bridge types
 * keep the plugin's identity. Never add the project's classpath to the IDE.
 */
class CompilerLoader(version: String, jars: Map<String, Path>) :
    ClassLoader(CompilerLoader::class.java.classLoader) {

    private val classes = HashMap<String, ByteArray>()
    private val resources = HashMap<String, ByteArray>()

    init {
        require(jars.keys == setOf("core", "dto-compiler", "apt") ||
                jars.keys == setOf("core", "dto-compiler", "ksp"))
        for ((artifact, file) in jars) {
            val expected = hashes.getProperty("$version.$artifact")
                ?: error("Unverified Jimmer $version ($artifact)")
            // Define classes from exactly the bytes checked, even if a sync replaces the jar.
            require(Files.size(file) in 1..8_388_608)
            val bytes = Files.readAllBytes(file)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            require(digest.joinToString("") { "%02x".format(it) } == expected) {
                "Unexpected Jimmer $version artifact: ${file.fileName}"
            }
            ZipInputStream(bytes.inputStream()).use { input ->
                while (true) {
                    val name = input.nextEntry?.name ?: break
                    if (name.startsWith("META-INF/jimmer/")) resources[name] = input.readBytes()
                    if (name.startsWith("org/babyfish/jimmer/") && name.endsWith(".class")) {
                        classes[name.removeSuffix(".class").replace('/', '.')] = input.readBytes()
                    }
                }
            }
        }
    }

    // JimmerVersionsKt reads its generation compatibility marker as a class resource.
    override fun getResourceAsStream(name: String) = when {
        name.startsWith("META-INF/jimmer/") -> resources[name]?.inputStream()
        name.startsWith("org/babyfish/jimmer/") && name.endsWith(".class") ->
            classes[name.removeSuffix(".class").replace('/', '.')]?.inputStream()
        else -> super.getResourceAsStream(name)
    }

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        val adapter = name.startsWith("cn.enaium.jimmer.buddy.compiler.impl.")
        if (!adapter && !name.startsWith("org.babyfish.jimmer.")) return super.loadClass(name, resolve)
        synchronized(getClassLoadingLock(name)) {
            findLoadedClass(name)?.let { return it }
            val bytes = if (adapter) {
                parent.getResourceAsStream(name.replace('.', '/') + ".class")?.use { it.readBytes() }
            } else classes[name]
            // Parent fallback would silently mix the bundled and project Jimmer versions.
            if (bytes == null) throw ClassNotFoundException(name)
            return defineClass(name, bytes, 0, bytes.size).also { if (resolve) resolveClass(it) }
        }
    }

    companion object {
        private val hashes = Properties().apply {
            requireNotNull(CompilerLoader::class.java.getResourceAsStream("/jimmer-sha256.properties")).use { load(it) }
        }
    }
}
