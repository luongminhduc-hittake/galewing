package io.github.hittake.galewing.command;

import io.github.hittake.galewing.EnchantRegistration;
import io.github.hittake.galewing.GalewingMessages;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * {@code /galewing give|book|reload}.
 *
 * <p>Every path that can fail says why in the sender's language instead of staying silent. A command
 * that does nothing and prints nothing is the hardest kind of bug to report.
 *
 * <p>Messages are read through a supplier rather than held directly, so a reload that switches
 * language changes the very next line this command prints.
 */
public final class GalewingCommand implements CommandExecutor, TabCompleter {

    /** Permission for the whole command; {@code op} by default in plugin.yml. */
    public static final String PERMISSION = "galewing.admin";

    /** Supplies the fresh configuration and language, and applies them on success. */
    @FunctionalInterface
    public interface Reloader {
        /**
         * @return the language now in use
         * @throws ReloadException when the configuration has a syntax error; nothing is applied and
         *                         the configuration already in force stays in force
         */
        String reload() throws ReloadException;
    }

    /** A reload that failed, carrying the reason to show the sender. */
    public static final class ReloadException extends Exception {
        public ReloadException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final EnchantRegistration registration;
    private final Supplier<GalewingMessages> messages;
    private final Reloader reloader;

    public GalewingCommand(EnchantRegistration registration,
                           Supplier<GalewingMessages> messages, Reloader reloader) {
        this.registration = registration;
        this.messages = messages;
        this.reloader = reloader;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(messages.get().component("command.no-permission"));
            return true;
        }
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "give" -> handleGive(sender, args, false);
            case "book" -> handleGive(sender, args, true);
            case "reload" -> handleReload(sender);
            default -> sendHelp(sender);
        }
        return true;
    }

    private void sendHelp(CommandSender sender) {
        GalewingMessages msg = messages.get();
        sender.sendMessage(msg.component("help.header"));
        sender.sendMessage(msg.component("help.give"));
        sender.sendMessage(msg.component("help.book"));
        sender.sendMessage(msg.component("help.reload"));
    }

    private void handleGive(CommandSender sender, String[] args, boolean book) {
        GalewingMessages msg = messages.get();
        if (args.length < 2) {
            sender.sendMessage(msg.component("command.player-required", "sub", args[0]));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(msg.component("command.player-missing", "player", args[1]));
            return;
        }

        // A netherite sword: the blade's damage comes from the item's own attack modifier, so the
        // highest tier makes the effect visible immediately instead of looking like a bug.
        ItemStack item = ItemStack.of(book ? Material.ENCHANTED_BOOK : Material.NETHERITE_SWORD);
        boolean enchanted = registration.stamp(item);
        give(target, item);

        if (enchanted) {
            sender.sendMessage(msg.component(
                    book ? "command.given-book" : "command.given", "player", target.getName()));
        } else {
            // The item is still stamped: it works, it just has no tooltip line until the restart.
            sender.sendMessage(msg.component("command.not-registered"));
        }
    }

    /**
     * Hands the item over, dropping it at the player's feet when the inventory is full.
     *
     * <p>Dropping rather than refusing matters: the item is already stamped, so silently discarding it
     * would destroy something the sender believes they gave.
     */
    private void give(Player target, ItemStack item) {
        var leftover = target.getInventory().addItem(item);
        if (leftover.isEmpty()) {
            return;
        }
        for (ItemStack rest : leftover.values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), rest);
        }
    }

    private void handleReload(CommandSender sender) {
        try {
            String language = reloader.reload();
            sender.sendMessage(messages.get().component("command.reloaded", "language", language));
        } catch (ReloadException ex) {
            // The previous configuration is still in force; say so, with the reason.
            sender.sendMessage(messages.get().component("command.reload-failed",
                    "reason", String.valueOf(ex.getMessage())));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias,
                                      String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }
        if (args.length == 1) {
            return filter(List.of("give", "book", "reload"), args[0]);
        }
        if (args.length == 2 && !args[0].equalsIgnoreCase("reload")) {
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                names.add(p.getName());
            }
            return filter(names, args[1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(option);
            }
        }
        return out;
    }
}
