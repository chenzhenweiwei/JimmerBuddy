import cn.enaium.jimmer.buddy.compiler.CompilerLoader;
import net.bytebuddy.jar.asm.*;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.jar.JarFile;

/** Check the packaged bytecode, including calls reachable only with IDEA PSI or richer entity models. */
final class AdapterLinkage extends ClassVisitor {
    private static final String PREFIX = "cn/enaium/jimmer/buddy/compiler/impl/";
    private final CompilerLoader loader;
    private int checked;

    private AdapterLinkage(CompilerLoader loader) {
        super(Opcodes.ASM9);
        this.loader = loader;
    }

    static void check(CompilerLoader loader, String backend) throws Exception {
        var source = CompilerLoader.class.getProtectionDomain().getCodeSource();
        var visitor = new AdapterLinkage(loader);
        try (var jar = new JarFile(Path.of(source.getLocation().toURI()).toFile())) {
            for (var entry : jar.stream().toList()) {
                String name = entry.getName();
                // Each backend has its own loader. Bridge and DTO input are shared by both.
                if (!name.startsWith(PREFIX) || !name.endsWith(".class") ||
                        name.startsWith(PREFIX + (backend.equals("Apt") ? "Ksp" : "Apt"))) continue;
                try (var bytes = jar.getInputStream(entry)) {
                    new ClassReader(bytes).accept(visitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                }
            }
        }
        if (visitor.checked == 0) throw new AssertionError("Missing adapter bytecode for " + backend);
    }

    @Override
    public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
        return new MethodVisitor(Opcodes.ASM9) {
            // Lookups check full descriptors (including return type) without invoking project code.
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                if (!owner.startsWith("org/babyfish/jimmer/")) return;
                try {
                    var lookup = MethodHandles.publicLookup();
                    var type = loader.loadClass(owner.replace('/', '.'));
                    var args = MethodType.fromMethodDescriptorString(desc, loader);
                    if (name.equals("<init>")) lookup.findConstructor(type, args);
                    else if (opcode == Opcodes.INVOKESTATIC) lookup.findStatic(type, name, args);
                    else lookup.findVirtual(type, name, args);
                    checked++;
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(owner + "." + name + desc, e);
                }
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                if (!owner.startsWith("org/babyfish/jimmer/")) return;
                try {
                    var lookup = MethodHandles.publicLookup();
                    var type = loader.loadClass(owner.replace('/', '.'));
                    var field = MethodType.fromMethodDescriptorString("()" + desc, loader).returnType();
                    if (opcode == Opcodes.GETSTATIC) lookup.findStaticGetter(type, name, field);
                    else if (opcode == Opcodes.GETFIELD) lookup.findGetter(type, name, field);
                    else throw new AssertionError("Unexpected write to " + owner + "." + name);
                    checked++;
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(owner + "." + name + desc, e);
                }
            }
        };
    }
}
