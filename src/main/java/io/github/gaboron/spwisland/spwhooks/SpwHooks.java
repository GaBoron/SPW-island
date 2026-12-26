// Generated from https://github.com/GaBoron/SPW-Hook-Helper by embed.py
package io.github.gaboron.spwisland.spwhooks;

import java.lang.reflect.*;
import java.util.*;
import java.util.function.Predicate;

/** One scope per plugin and host loader. Only successful resolutions are retained. */
public final class SpwHooks {
    public static final String VERSION = "1.21.0-dev25-r1";
    public static final String CONTROLLER = "com.xuncorp.voxzen.service.PlaybackController";
    public static final String SERVICE = "com.xuncorp.voxzen.service.PlaybackService";
    public static final String MEDIA = "com.xuncorp.pisces.PiscesMediaItem";
    public static final String NAVIGATION = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt";

    @FunctionalInterface
    public interface Resolver<T> {
        T find(SpwHooks host) throws Exception;
    }

    /** Identity keys allow independent plugins to reuse diagnostic names safely. */
    public static final class Point<T> {
        private final String name;
        private final Resolver<T> resolver;

        public Point(String name, Resolver<T> resolver) {
            this.name = Objects.requireNonNull(name);
            this.resolver = Objects.requireNonNull(resolver);
        }
    }

    private final ClassLoader loader;
    private final Map<Point<?>, Object> cache = new IdentityHashMap<>();

    public SpwHooks(ClassLoader loader) {
        this.loader = Objects.requireNonNull(loader);
    }

    public ClassLoader loader() { return loader; }

    @SuppressWarnings("unchecked")
    public synchronized <T> T resolve(Point<T> point) throws ReflectiveOperationException {
        if (cache.containsKey(point)) return (T) cache.get(point);
        try {
            T result = Objects.requireNonNull(point.resolver.find(this));
            cache.put(point, result);
            return result;
        } catch (Exception | LinkageError failure) {
            throw new ReflectiveOperationException(VERSION + " / " + point.name + ": " + failure, failure);
        }
    }

    public static final Point<Class<?>> PLAYBACK = new Point<>("playback.controller",
            host -> host.loader.loadClass(CONTROLLER));

    public static final Point<Field> SERVICE_FIELD = new Point<>("playback.service", host -> {
        var service = host.loader.loadClass(SERVICE);
        var field = unique(host.loader.loadClass(CONTROLLER).getDeclaredFields(),
                f -> Modifier.isStatic(f.getModifiers()) && f.getType() == service, SERVICE);
        if (!field.trySetAccessible()) throw new IllegalAccessException(field.toString());
        return field;
    });

    public static final Point<Method> SPEED = control("getPlaybackSpeed", float.class);
    public static final Point<Method> CHANGE_SPEED = control("changeSpeed", void.class, float.class);
    public static final Point<Method> CHANGE_VOLUME = control("changeVolume", void.class, float.class);
    public static final Point<Method> QUEUE_FLOW = new Point<>("queue.flow", host -> {
        var method = host.loader.loadClass(CONTROLLER).getMethod("getPlaybackQueueState");
        if (!host.loader.loadClass("kotlinx.coroutines.flow.StateFlow").isAssignableFrom(method.getReturnType()))
            throw new NoSuchMethodException(method.toString());
        return method;
    });
    public static final Point<Method> CHANGE_MODE = new Point<>("queue.changeMode", host ->
            unique(host.loader.loadClass(CONTROLLER).getMethods(), m -> m.getName().equals("changePlaybackMode")
                    && m.getReturnType() == void.class && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].isEnum(), "changePlaybackMode"));

    public static final Point<QueueLayout> QUEUE = new Point<>("queue.layout", host -> {
        var flow = host.resolve(QUEUE_FLOW);
        var state = QueueLayout.element(flow.getGenericReturnType());
        return QueueLayout.inspect(state, host.resolve(CHANGE_MODE).getParameterTypes()[0]);
    });

    public static final Point<Method> ENTRY_KEY = new Point<>("queue.entryKey", host -> {
        var entry = host.resolve(QUEUE).entry();
        var owner = host.loader.loadClass("com.xuncorp.voxzen.service.PlaybackCommand$MoveBefore");
        var method = unique(owner.getDeclaredMethods(), m -> Modifier.isStatic(m.getModifiers())
                && m.getReturnType() == String.class && Arrays.equals(m.getParameterTypes(), new Class<?>[]{entry}),
                "entry key");
        if (!method.trySetAccessible()) throw new IllegalAccessException(method.toString());
        return method;
    });

    private static final Point<Method[]> MEDIA_FIELDS = new Point<>("media.fields", host ->
            QueueLayout.getters(host.loader.loadClass(MEDIA), "(" + "Ljava/lang/String;".repeat(6) + ")V"));
    public static final Point<Method> MEDIA_ID = new Point<>("media.id", host -> host.resolve(MEDIA_FIELDS)[0]);
    public static final Point<Method> MEDIA_PATH = new Point<>("media.path", host -> host.resolve(MEDIA_FIELDS)[5]);
    public static final Point<Method> TITLE = new Point<>("media.title", l -> QueueLayout.media(l.loader, "getUiTitle"));
    public static final Point<Method> ARTIST = new Point<>("media.artist", l -> QueueLayout.media(l.loader, "getUiArtist"));
    public static final Point<Method> LYRICS_CLOCK = new Point<>("lyrics.clock", host -> {
        var service = host.loader.loadClass(SERVICE);
        var method = unique(service.getDeclaredMethods(), m -> Modifier.isStatic(m.getModifiers())
                && m.getName().startsWith("lyricsClock$lambda$") && m.getReturnType() == long.class
                && Arrays.equals(m.getParameterTypes(), new Class<?>[]{service}), "lyrics clock");
        if (!method.trySetAccessible()) throw new IllegalAccessException(method.toString());
        return method;
    });

    private static Point<Method> control(String name, Class<?> result, Class<?>... parameters) {
        return new Point<>("playback." + name, host -> {
            var method = host.loader.loadClass(CONTROLLER).getMethod(name, parameters);
            if (method.getReturnType() != result || Modifier.isStatic(method.getModifiers()))
                throw new NoSuchMethodException(method.toString());
            return method;
        });
    }

    public static <T> T unique(T[] candidates, Predicate<T> predicate, String description)
            throws ReflectiveOperationException {
        var matches = Arrays.stream(candidates).filter(predicate).toList();
        if (matches.size() != 1)
            throw new ReflectiveOperationException(description + " expected one match, found " + matches.size());
        return matches.getFirst();
    }
}
