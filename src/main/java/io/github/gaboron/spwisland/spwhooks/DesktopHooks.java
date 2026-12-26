// Generated from https://github.com/GaBoron/SPW-Hook-Helper by embed.py
package io.github.gaboron.spwisland.spwhooks;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.AccessFlag;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;

import static io.github.gaboron.spwisland.spwhooks.SpwHooks.Point;

/** Resolve targets without initializing Compose or registering hooks. */
public final class DesktopHooks {
    private DesktopHooks() {}

    public record Site(Method target, Class<?> caller) {}
    private static final String NAV = SpwHooks.NAVIGATION.replace('.', '/');
    private static final String SIGNATURE = "(Landroidx/compose/runtime/Composer;I)V";
    private static final String SCOPE = "com/moriafly/salt/ui/popup/PopupMenuScope";

    public static final Point<Site> NAVIGATION = new Point<>("desktop.navigation", host -> {
        var loader = host.loader();
        var method = method(loader, SpwHooks.NAVIGATION, "AppNavigation", SIGNATURE);
        var caller = locate(loader, "\u090e", NAV, candidate -> calls(candidate).stream()
                .anyMatch(call -> call.opcode() == Opcode.INVOKESTATIC && call.owner().asInternalName().equals(NAV)
                        && call.name().equalsString("AppNavigation") && call.type().equalsString(SIGNATURE)));
        return new Site(method, loader.loadClass(owner(caller)));
    });

    public static final Point<Method> PLAYER_MENU = new Point<>("desktop.playerMenu", host -> {
        var builder = locate(host.loader(), "\u0169", SCOPE, candidate -> {
            if (!candidate.flags().has(AccessFlag.STATIC)
                    || !candidate.methodType().stringValue().endsWith("L" + SCOPE + ";)Lkotlin/Unit;")) return false;
            var calls = calls(candidate);
            return calls.stream().anyMatch(c -> c.owner().asInternalName().equals("com/xuncorp/voxzen/util/AppConfig")
                    && c.name().equalsString("getDesktopLyrics") && c.type().equalsString("()Z"))
                    && calls.stream().anyMatch(c -> c.owner().asInternalName().equals(SCOPE)
                    && c.name().equalsString("item$default"));
        });
        return method(host.loader(), owner(builder), builder.methodName().stringValue(), builder.methodType().stringValue());
    });

    private static List<InvokeInstruction> calls(MethodModel method) {
        return method.code().stream().flatMap(code -> code.elementList().stream())
                .filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast).toList();
    }

    private static String owner(MethodModel method) {
        return method.parent().orElseThrow().thisClass().asInternalName().replace('/', '.');
    }

    private static Method method(ClassLoader loader, String owner, String name, String descriptor) throws Exception {
        var signature = MethodType.fromMethodDescriptorString(descriptor, loader);
        var method = loader.loadClass(owner).getDeclaredMethod(name, signature.parameterArray());
        if (method.getReturnType() != signature.returnType() || !method.trySetAccessible())
            throw new NoSuchMethodException(owner + "." + name + descriptor);
        return method;
    }

    // Validate the known owner first. On relocation scan only top-level desktop classes, never load candidates.
    static MethodModel locate(ClassLoader loader, String hint, String marker, Predicate<MethodModel> test)
            throws Exception {
        String prefix = "androidx/compose/ui/";
        var parser = ClassFile.of();
        try (var stream = loader.getResourceAsStream(prefix + hint + ".class")) {
            if (stream != null) {
                var hits = parser.parse(stream.readAllBytes()).methods().stream().filter(test).toList();
                if (hits.size() == 1) return hits.getFirst();
            }
        }
        var resource = Objects.requireNonNull(loader.getResource(NAV + ".class"));
        var connection = (JarURLConnection) resource.openConnection();
        connection.setUseCaches(false);
        var hits = new ArrayList<MethodModel>();
        try (var jar = connection.getJarFile()) {
            for (var entry : Collections.list(jar.entries())) {
                String path = entry.getName();
                if (!path.startsWith(prefix) || path.lastIndexOf('/') != prefix.length() - 1
                        || path.contains("$") || !path.endsWith(".class")) continue;
                try (var stream = jar.getInputStream(entry)) {
                    var bytes = stream.readAllBytes();
                    if (new String(bytes, StandardCharsets.ISO_8859_1).contains(marker))
                        parser.parse(bytes).methods().stream().filter(test).forEach(hits::add);
                }
            }
        }
        if (hits.size() != 1) throw new NoSuchMethodException(marker + " matches: " + hits.size());
        return hits.getFirst();
    }
}
