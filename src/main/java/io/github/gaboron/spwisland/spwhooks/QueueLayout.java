// Generated from https://github.com/GaBoron/SPW-Hook-Helper by embed.py
package io.github.gaboron.spwisland.spwhooks;

import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.reflect.*;
import java.util.*;

import static io.github.gaboron.spwisland.spwhooks.SpwHooks.unique;

/** The two order/index pairs have identical types. Follow constructor slots to the getters. */
public record QueueLayout(Class<?> state, Class<?> entry, Method mode, Method original, Method index,
                          Method shuffled, Method shuffledIndex, Method ready, Method slot, Method media) {
    static Class<?> element(Type container) {
        Type item = ((ParameterizedType) container).getActualTypeArguments()[0];
        return (Class<?>) (item instanceof ParameterizedType p ? p.getRawType() : item);
    }

    static List<MethodModel> methods(Class<?> type) throws IOException {
        String path = "/" + type.getName().replace('.', '/') + ".class";
        try (var input = type.getResourceAsStream(path)) {
            if (input == null) throw new FileNotFoundException(path);
            return ClassFile.of().parse(input.readAllBytes()).methods();
        }
    }

    static QueueLayout inspect(Class<?> state, Class<?> mode) throws Exception {
        String descriptor = "(" + mode.descriptorString() + "Ljava/util/List;ILjava/util/List;IZ)V";
        var getters = getters(state, descriptor);
        var entry = element(getters[1].getGenericReturnType());
        if (element(getters[3].getGenericReturnType()) != entry) throw new IOException("Queue entry types differ");
        var slot = unique(entry.getDeclaredMethods(), m -> m.getParameterCount() == 0
                && m.getReturnType() == int.class && !m.getName().equals("hashCode"), "entry slot");
        var media = unique(entry.getMethods(), m -> m.getParameterCount() == 0
                && m.getReturnType() == Object.class, "entry media");
        return new QueueLayout(state, entry, getters[0], getters[1], getters[2], getters[3],
                getters[4], getters[5], slot, media);
    }

    static Method[] getters(Class<?> state, String descriptor) throws Exception {
        var members = methods(state);
        var init = unique(members.toArray(MethodModel[]::new), m -> m.methodName().equalsString("<init>")
                && m.methodType().equalsString(descriptor), descriptor);
        var reads = new HashMap<String, List<String>>();
        for (var method : members) {
            if (!method.methodType().stringValue().startsWith("()") || method.code().isEmpty()) continue;
            var code = instructions(method);
            if (code.size() == 3 && code.getFirst() instanceof LoadInstruction load && load.slot() == 0
                    && code.get(1) instanceof FieldInstruction field && field.opcode() == Opcode.GETFIELD
                    && code.getLast() instanceof ReturnInstruction) {
                reads.computeIfAbsent(field.name().stringValue(), k -> new ArrayList<>())
                        .add(method.methodName().stringValue());
            }
        }
        var getters = new Method[6];
        var code = instructions(init);
        for (int i = 2; i < code.size(); i++) {
            if (!(code.get(i) instanceof FieldInstruction field) || field.opcode() != Opcode.PUTFIELD) continue;
            if (!(code.get(i - 1) instanceof LoadInstruction param)
                    || !(code.get(i - 2) instanceof LoadInstruction receiver) || receiver.slot() != 0
                    || param.slot() < 1 || param.slot() > 6 || getters[param.slot() - 1] != null)
                throw new IOException("Unexpected constructor assignment");
            var names = reads.getOrDefault(field.name().stringValue(), List.of());
            if (names.size() != 1) throw new IOException("Getter count for slot " + param.slot() + ": " + names.size());
            getters[param.slot() - 1] = state.getMethod(names.getFirst());
        }
        if (Arrays.stream(getters).anyMatch(Objects::isNull) || new HashSet<>(List.of(getters)).size() != 6)
            throw new IOException("Incomplete constructor getters");
        return getters;
    }

    private static List<Instruction> instructions(MethodModel method) {
        return method.code().orElseThrow().elementList().stream().filter(Instruction.class::isInstance)
                .map(Instruction.class::cast).toList();
    }

    static Method media(ClassLoader loader, String formatter) throws Exception {
        var type = loader.loadClass(SpwHooks.MEDIA);
        var formatters = methods(loader.loadClass("com.xuncorp.voxzen.util.PiscesUtilKt"));
        var names = new HashSet<String>();
        for (var method : formatters) {
            if (!method.methodName().equalsString(formatter)) continue;
            for (var op : instructions(method)) {
                if (op instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
                        && call.owner().asInternalName().equals(type.getName().replace('.', '/'))
                        && call.type().equalsString("()Ljava/lang/String;")) names.add(call.name().stringValue());
            }
        }
        if (names.size() != 1) throw new NoSuchMethodException(formatter + " media getters: " + names.size());
        return type.getMethod(names.iterator().next());
    }
}
