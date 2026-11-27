package io.github.hittake.galewing;

import org.bukkit.NamespacedKey;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Marks an item as a Galewing blade and, when it exists, adds the enchantment for display.
 *
 * <p>Two layers, and they must always go together:
 * <ol>
 *   <li>the persistent data container gets {@code galewing:blade = 1}. <b>Always</b>, with no
 *       condition. This is what {@link Blade#carriesEnchant} reads, and it is why a blade given
 *       before the restart still cuts;</li>
 *   <li>{@code addUnsafeEnchantment} is applied <b>if</b> the enchantment resolves. That makes the
 *       tooltip line and the table entry appear.</li>
 * </ol>
 *
 * <p>On the first start after installing, the datapack has not been read yet, so the enchantment does
 * not exist. That is not an error: the item is still a blade, and the caller is told so it can say
 * what happened instead of leaving the player wondering.
 */
public final class EnchantRegistration {

    private final Plugin plugin;
    private final NamespacedKey bladeKey;
    private final NamespacedKey enchantKey;
    /** True once the "not registered yet" warning has been written, so it is said once per start. */
    private boolean warnedNotRegistered;

    public EnchantRegistration(Plugin plugin) {
        this.plugin = plugin;
        this.bladeKey = new NamespacedKey(plugin, "blade");
        this.enchantKey = new NamespacedKey(plugin, GalewingConfig.ENCHANT_ID);
    }

    /** The enchantment, or {@code null} before the datapack has been loaded by a restart. */
    public Enchantment enchantment() {
        try {
            return RegistryAccess.registryAccess()
                    .getRegistry(RegistryKey.ENCHANTMENT)
                    .get(enchantKey);
        } catch (Exception ex) {
            return null;
        }
    }

    /** Whether the datapack-registered enchantment exists right now. */
    public boolean isRegistered() {
        return enchantment() != null;
    }

    /**
     * Stamps one stack.
     *
     * @return {@code true} if the enchantment was also applied, {@code false} if only the PDC was set
     *         because the enchantment does not exist yet
     */
    public boolean stamp(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(bladeKey, PersistentDataType.BYTE, (byte) 1);

        Enchantment enchant = enchantment();
        boolean applied = false;
        if (enchant != null) {
            meta.addEnchant(enchant, 1, true);
            applied = true;
        } else if (!warnedNotRegistered) {
            warnedNotRegistered = true;
            plugin.getLogger().warning("Enchantment " + enchantKey
                    + " is not registered yet. Restart the server once to load the datapack."
                    + " Items given now still work; their tooltip line appears after the restart.");
        }
        stack.setItemMeta(meta);
        return applied;
    }

    /** The PDC key marking a blade; exposed for tests that build an item by hand. */
    NamespacedKey bladeKey() {
        return bladeKey;
    }
}
