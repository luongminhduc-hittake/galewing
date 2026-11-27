package io.github.hittake.galewing;

import java.lang.reflect.Proxy;
import java.util.logging.Logger;
import net.kyori.adventure.key.Key;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * Minimal stand-ins for the two Bukkit types the production code touches outside a server.
 *
 * <p>They exist so tests exercise the real classes — a {@code NamespacedKey} really is built from the
 * plugin, a distance really is measured against a world — instead of production code growing null
 * checks that exist only for tests.
 */
final class Stubs {

    private Stubs() {
    }

    /** A plugin that answers {@code getLogger}, {@code namespace} and {@code getName}. */
    static Plugin plugin(String name) {
        Logger log = Logger.getLogger("galewing-stub-" + name + "-" + System.nanoTime());
        log.setUseParentHandlers(false);
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getLogger" -> log;
                    case "namespace" -> name;
                    case "getName" -> name;
                    case "toString" -> "StubPlugin[" + name + "]";
                    default -> null;
                });
    }

    /**
     * A world good enough for {@code Location.distance}/{@code distanceSquared}, which refuse a null
     * world even when both points share it.
     */
    static World world() {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(),
                new Class[]{World.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "key" -> Key.key("minecraft:overworld");
                    case "getName" -> "world";
                    case "toString" -> "StubWorld";
                    case "hashCode" -> 7;
                    case "equals" -> args != null && args[0] == proxy;
                    default -> null;
                });
    }
}
