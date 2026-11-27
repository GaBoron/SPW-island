// SPDX-License-Identifier: GPL-3.0-only
// Structural discovery adapted from GaBoron/SPW-Lyrics (MIT), Copyright (c) 2026 GaBoron.
// The original license is retained in licenses/SPW-Lyrics-MIT.txt.
package io.github.gaboron.spwisland.host;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;

/** Finds the main surface and its player sheet state without assuming obfuscated names. */
public record HostPlayerTarget(Member composition, String caller, Member sheetLocal, Member expanded) {
    public record Member(String owner, String name, String descriptor) {}
    private record Body(Member member, List<Member> calls, String surfaceTrace) {}
    private static final String COMPOSER = "Landroidx/compose/runtime/Composer;";
    private static final String SURFACE_TRACE = "com.xuncorp.voxzen.ui.main.surface.MainSurface";
    private static final String CONTENT_TRACE = SURFACE_TRACE + "Content (";
    private static final String ROOT_TRACE = SURFACE_TRACE + " (";
    private static final String SHEET = "com/xuncorp/voxzen/ui/component/PlayerSheetState";
    private static final String LOCAL = "()Landroidx/compose/runtime/ProvidableCompositionLocal;";
    private static final String SHEET_LOCAL = "()Landroidx/compose/runtime/ProvidableCompositionLocal<L" + SHEET + ";>;";

    public static HostPlayerTarget discover(Class<?> host) throws Exception {
        return discover(source(host));
    }

    public static HostPlayerTarget discover(Path archive) throws IOException {
        var bodies = new ArrayList<Body>();
        var sheetLocals = new ArrayList<Member>();
        if (Files.isDirectory(archive)) {
            try (var files = Files.walk(archive)) {
                var entries = files.filter(p -> p.toString().endsWith(".class")).iterator();
                while (entries.hasNext()) parse(Files.readAllBytes(entries.next()), bodies, sheetLocals);
            }
        } else try (var jar = new JarFile(archive.toFile())) {
            for (var entry : Collections.list(jar.entries())) {
                if (!entry.getName().endsWith(".class")) continue;
                try (var input = jar.getInputStream(entry)) { parse(input.readAllBytes(), bodies, sheetLocals); }
            }
        }
        // The outer surface owns both navigation and the sheet, including replacement page content.
        var surface = unique(bodies.stream().filter(b -> ROOT_TRACE.equals(b.surfaceTrace)
            && b.member.descriptor.endsWith(COMPOSER + "I)V")).toList(), "main surface").member;
        var content = unique(bodies.stream().filter(b -> CONTENT_TRACE.equals(b.surfaceTrace)
            && b.member.owner.equals(surface.owner)).toList(), "main surface content");
        var sheetLocal = unique(sheetLocals.stream().filter(content.calls::contains).toList(), "player sheet local");
        var expanded = unique(content.calls.stream().filter(c -> c.owner.equals(SHEET)
            && c.descriptor.equals("()Z")).distinct().toList(), "expanded player");
        var caller = unique(bodies.stream().filter(b -> !b.member.owner.equals(surface.owner))
            .flatMap(b -> b.calls.stream().filter(surface::equals).map(call -> b.member.owner))
            .toList(), "main surface call site");
        return new HostPlayerTarget(surface, caller, sheetLocal, expanded);
    }

    private static Path source(Class<?> host) throws Exception {
        var location = host.getProtectionDomain().getCodeSource();
        if (location != null && location.getLocation().getProtocol().equals("file"))
            return Path.of(location.getLocation().toURI());
        var resource = host.getResource("/" + host.getName().replace('.', '/') + ".class");
        if (resource != null && resource.getProtocol().equals("jar")) {
            var archive = ((JarURLConnection) resource.openConnection()).getJarFileURL();
            if (archive.getProtocol().equals("file")) return Path.of(archive.toURI());
        }
        throw new IOException("Host code source is unavailable");
    }

    private static void parse(byte[] bytes, List<Body> bodies, List<Member> sheetLocals) {
        if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
        // Inspect relevant bytecode only; parsing does not initialize or execute host classes.
        var pool = new String(bytes, StandardCharsets.ISO_8859_1);
        if (!pool.contains(COMPOSER) && !pool.contains(SHEET_LOCAL))
            return;
        var type = ClassFile.of().parse(bytes);
        var owner = type.thisClass().asInternalName();
        for (var method : type.methods()) {
            if (method.code().isEmpty()) continue;
            var descriptor = method.methodType().stringValue();
            if (descriptor.equals(LOCAL) && method.flags().has(AccessFlag.STATIC)) {
                method.findAttribute(Attributes.signature()).map(attribute -> attribute.signature().stringValue())
                    .filter(SHEET_LOCAL::equals)
                    .ifPresent(signature -> sheetLocals.add(new Member(owner, method.methodName().stringValue(), descriptor)));
            }
            if (!descriptor.contains(COMPOSER)) continue;
            var calls = new ArrayList<Member>();
            String surfaceTrace = null;
            for (var instruction : method.code().get()) {
                if (instruction instanceof InvokeInstruction call)
                    calls.add(new Member(call.owner().asInternalName(), call.name().stringValue(), call.type().stringValue()));
                if (instruction instanceof ConstantInstruction.LoadConstantInstruction constant
                    && constant.constantValue() instanceof String trace) {
                    if (trace.startsWith(ROOT_TRACE)) surfaceTrace = ROOT_TRACE;
                    if (trace.startsWith(CONTENT_TRACE)) surfaceTrace = CONTENT_TRACE;
                }
            }
            bodies.add(new Body(new Member(owner, method.methodName().stringValue(), descriptor),
                List.copyOf(calls), surfaceTrace));
        }
    }

    private static <T> T unique(List<T> matches, String role) throws IOException {
        if (matches.size() != 1) throw new IOException(role + ": expected one match, found " + matches.size());
        return matches.getFirst();
    }
}
