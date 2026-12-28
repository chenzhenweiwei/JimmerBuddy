import cn.enaium.jimmer.buddy.compiler.CompilerLoader;
import cn.enaium.jimmer.buddy.compiler.CompilerAdapter;
import cn.enaium.jimmer.buddy.compiler.VersionResolver;
import cn.enaium.jimmer.buddy.compiler.Backend;
import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.*;
import java.io.File;
import java.lang.reflect.Proxy;
import com.google.devtools.ksp.processing.*;
import kotlin.KotlinVersion;
import java.nio.file.*;
import java.util.*;

/** Exercises the production loader and adapter calls without requiring an IDE or running project processors. */
public class CompilerMatrix {
    private static final String IMPL = "cn.enaium.jimmer.buddy.compiler.impl.";
    private static final String JIMMER = "org.babyfish.jimmer.";
    private static final JavaCompiler JAVAC = ToolProvider.getSystemJavaCompiler();

    @SupportedAnnotationTypes("*")
    public static class Probe extends AbstractProcessor {
        private final CompilerLoader loader;
        private final Path root;
        private boolean ran;

        Probe(CompilerLoader loader, Path root) {
            this.loader = loader;
            this.root = root;
        }

        public SourceVersion getSupportedSourceVersion() { return SourceVersion.latestSupported(); }

        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
            if (ran || round.processingOver()) return false;
            ran = true;
            try {
                var calls = loader.loadClass(IMPL + "AptCalls");
                var instance = calls.getField("INSTANCE").get(null);
                calls.getMethod("generate", ProcessingEnvironment.class, Map.class, RoundEnvironment.class,
                        Set.class, Set.class).invoke(instance, processingEnv, Map.of(), round, Set.of("example.Book"), Set.of());
                var input = loader.loadClass(IMPL + "DtoInput");
                var file = input.getMethod("file", Path.class, String.class).invoke(input.getField("INSTANCE").get(null),
                        root.resolve("src/main/dto/Book.dto"), "export example.Book\nBookView { id name }");
                var dto = calls.getMethod("dto", ProcessingEnvironment.class, Map.class,
                        loader.loadClass(JIMMER + "dto.compiler.DtoFile"), String.class, boolean.class);
                dto.invoke(instance, processingEnv, Map.of(), file, null, true);
                dto.invoke(instance, processingEnv, Map.of(), file, null, false);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            return false;
        }
    }

    private static void test(Path dir, String dependencies) throws Exception {
        var version = dir.getFileName().toString();
        var root = Files.createTempDirectory("jimmer-check");
        Files.createFile(root.resolve("pom.xml"));
        var book = Files.writeString(root.resolve("Book.java"),
            "package example; import org.babyfish.jimmer.sql.*; @Entity public interface Book { @Id long id(); String name(); }");
        var sources = Files.createDirectory(root.resolve("generated"));
        var lib = dir.resolve("core.jar") + File.pathSeparator + dir.resolve("sql.jar") + File.pathSeparator + dependencies;
        var jars = new HashMap<String, Path>();
        for (var module : List.of("core", "dto-compiler", "apt")) jars.put(module, dir.resolve(module + ".jar"));
        var loader = new CompilerLoader(version, jars);
        AdapterLinkage.check(loader, "Apt");
        // The marker is independent of the published version and must come from this core jar.
        try (var zip = new java.util.zip.ZipFile(dir.resolve("core.jar").toFile())) {
            String marker = "META-INF/jimmer/code_generation";
            if (!Arrays.equals(loader.getResourceAsStream(marker).readAllBytes(),
                    zip.getInputStream(zip.getEntry(marker)).readAllBytes())) throw new AssertionError("wrong marker");
        }
        var invalid = new HashMap<>(jars);
        invalid.put("apt", dir.resolve("core.jar"));
        try {
            new CompilerLoader(version, invalid);
            throw new AssertionError("wrong artifact accepted");
        } catch (IllegalArgumentException expected) { /* reject substituted jars before class loading */ }
        if (loader.loadClass(JIMMER + "sql.Entity").getClassLoader() != loader) throw new AssertionError("parent leak");
        try {
            loader.loadClass(JIMMER + "ksp.Context");
            throw new AssertionError("unselected processor leaked from plugin");
        } catch (ClassNotFoundException expected) { /* selected artifacts only */ }
        try (var manager = JAVAC.getStandardFileManager(null, null, null)) {
            var task = JAVAC.getTask(null, manager, null, List.of("-proc:only", "-classpath", lib, "-s",
                sources.toString()), null, manager.getJavaFileObjects(book));
            task.setProcessors(List.of(new Probe(loader, root)));
            if (!task.call()) throw new AssertionError("generation failed");
            // Do not let javac regenerate files and hide mismatches between the plugin and project.
            var files = new ArrayList<Path>();
            files.add(book);
            try (var generated = Files.walk(sources)) {
                generated.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
            }
            var compile = JAVAC.getTask(null, manager, null, List.of("-proc:none", "-classpath", lib, "-d",
                root.toString()), null, manager.getJavaFileObjectsFromPaths(files));
            if (!compile.call() || !Files.exists(root.resolve("example/BookFetcher.class")) ||
                    !Files.exists(root.resolve("example/dto/BookView.class"))) throw new AssertionError("compile failed");
        }
        jars.remove("apt");
        jars.put("ksp", dir.resolve("ksp.jar"));
        var ksp = new CompilerLoader(version, jars);
        AdapterLinkage.check(ksp, "Ksp");
        var adapter = (CompilerAdapter) ksp.loadClass(IMPL + "KspAdapter").getConstructor().newInstance();
        if (!adapter.modifiers().contains("specification")) throw new AssertionError("missing modifier");
        if (adapter.specificationFunctions().isEmpty()) throw new AssertionError("missing query functions");
        var compiler = adapter.getClass().getDeclaredMethod("getCompiler");
        compiler.setAccessible(true);
        compiler.invoke(adapter);
        // Exercise KSP option extraction without inventing an IDE symbol resolver.
        var env = new SymbolProcessorEnvironment(Map.of(), KotlinVersion.CURRENT, stub(CodeGenerator.class), stub(KSPLogger.class));
        var options = ksp.loadClass(IMPL + "KspOptions").getConstructor(SymbolProcessorEnvironment.class).newInstance(env);
        options.getClass().getMethod("getDefaultNullableInputModifier").invoke(options);
        System.out.println(version + " OK");
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, method, args) -> {
            throw new AssertionError("unexpected KSP callback " + method);
        }));
    }

    public static void main(String[] args) throws Exception {
        var paths = List.of(Path.of("jimmer-apt-0.9.119.jar"), Path.of("jimmer-core-0.9.119.jar"),
                Path.of("jimmer-dto-compiler-0.9.119.jar"));
        VersionResolver.INSTANCE.match(paths, Backend.APT, Set.of("0.9.119"));
        try {
            VersionResolver.INSTANCE.match(paths, Backend.APT, Set.of("0.11.4"));
            throw new AssertionError("Mixed versions accepted");
        } catch (IllegalStateException expected) { /* must refuse mismatched dependencies */ }
        for (int i = 1; i < args.length; i++) test(Path.of(args[i]), args[0]);
    }
}
