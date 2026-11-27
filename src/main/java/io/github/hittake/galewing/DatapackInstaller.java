package io.github.hittake.galewing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Generates and installs the datapack that registers the enchantment.
 *
 * <p>Minecraft reads enchantments at world load. A plugin cannot add one to a running server, so the
 * pack is written to {@code <world>/datapacks/galewing/} on enable and takes effect on the next
 * restart. That is why the two layers are separate: the datapack makes the enchantment <i>exist</i>
 * (table, tooltip, {@code /enchant}); the persistent data container decides at runtime whether an
 * item is a blade. The item works from the first start; the tooltip line and the table entry appear
 * after the restart.
 *
 * <p>Rendering is split from writing on purpose: {@link #render} is a pure function of the config
 * and produces {@code path → content}, so the whole pack is asserted by a unit test with no server
 * and no filesystem. {@link #install} only does I/O.
 */
public final class DatapackInstaller {

    /** Directory name inside {@code datapacks/}. */
    public static final String PACK_NAME = "galewing";

    /** Data pack format of the 26.3 data pack system, not the resource pack format. */
    public static final int PACK_FORMAT = 121;

    /** Full id of the enchantment, in the form Minecraft uses. */
    public static final String ENCHANT_KEY = "galewing:" + GalewingConfig.ENCHANT_ID;

    /** Vanilla tags the enchantment is added to. */
    private static final String[] ENCHANTMENT_TAGS = {
            "in_enchanting_table",
            "double_trade_price",
            "tradeable",
            "on_random_loot",
            "on_traded_equipment",
    };

    private DatapackInstaller() {
    }

    /**
     * Every file of the pack, keyed by its path relative to the pack root.
     *
     * <p>Seven entries: the pack metadata, the enchantment, and six vanilla tags. Order is insertion
     * order so the output is stable between runs.
     */
    public static Map<String, String> render(GalewingConfig cfg) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", packMcmeta());
        files.put("data/galewing/enchantment/" + GalewingConfig.ENCHANT_ID + ".json",
                enchantJson(cfg));
        for (String tag : ENCHANTMENT_TAGS) {
            files.put("data/minecraft/tags/enchantment/" + tag + ".json", enchantTag(tag, false));
        }
        // On_mob_spawn_equipment is written empty on purpose: vanilla defines it as a reference to
        // #minecraft:non_treasure, so filling non_treasure would put this enchantment on mobs. Merging
        // with no values leaves vanilla's own reference in place and adds nothing of ours.
        files.put("data/minecraft/tags/enchantment/on_mob_spawn_equipment.json",
                enchantTag("on_mob_spawn_equipment", true));
        return files;
    }

    /** {@code pack.mcmeta}; {@code min_format}/{@code max_format} of the 26.3 data pack system. */
    public static String packMcmeta() {
        return "{\"pack\":{\"description\":\"Galewing enchantment\","
                + "\"min_format\":" + PACK_FORMAT + ",\"max_format\":" + PACK_FORMAT + "}}";
    }

    /**
     * The enchantment definition.
     *
     * <p>Two details that are easy to get wrong, both from the vanilla schema:
     * <ul>
     *   <li>{@code supported_items} takes <b>one</b> item id or <b>one</b> tag id. A list holding a
     *       {@code #tag} string fails to parse, and the whole enchantment is dropped;</li>
     *   <li>{@code slots} entries must be vanilla slot names; {@code mainhand} is one.</li>
     * </ul>
     *
     * <p>{@code effects} is empty because this plugin applies its behaviour from its own tick loop;
     * the enchantment exists to be seen, traded and rolled, not to carry vanilla effects.
     */
    public static String enchantJson(GalewingConfig cfg) {
        String name = Json.quote(cfg.plainDisplayName());
        return """
                {
                  "description": {"text": %s, "color": "gold"},
                  "supported_items": "#minecraft:swords",
                  "weight": %d,
                  "max_level": 1,
                  "min_cost": {"base": %d, "per_level_above_first": 0},
                  "max_cost": {"base": %d, "per_level_above_first": 0},
                  "anvil_cost": %d,
                  "slots": ["mainhand"],
                  "effects": {}
                }""".formatted(
                        // Gold keeps the table entry and the tooltip line the same colour as the
                        // name used in messages, so one enchantment does not look like two.
                        name,
                        WEIGHT,
                        MIN_COST,
                        MAX_COST,
                        ANVIL_COST);
    }

    /**
     * Rarity in the enchanting table's roll.
     *
     * <p>Vanilla uses 1–10; higher is rarer. A blade that takes the sword out of your hand for half a
     * minute is a strong effect, and giving it the most common weight would make it the first
     * enchantment most players see. 5 puts it mid-table: findable, not routine.
     */
    public static final int WEIGHT = 5;

    /**
     * Enchanting-table level cost.
     *
     * <p>30 is the level a player reaches with a full bookshelf ring, so the blade is offered at the
     * top of the table rather than at level 5. It also means a single roll at 30 has a real chance of
     * it, since the table picks from the pool of enchantments whose cost range contains the level.
     */
    public static final int MIN_COST = 25;

    public static final int MAX_COST = 45;

    /** Anvil cost: a repair or a merge costs this much, so the blade cannot be duplicated cheaply. */
    public static final int ANVIL_COST = 8;

    /**
     * A vanilla tag entry.
     *
     * <p>{@code "replace": false} is deliberate: another plugin's enchantments in the same tag must
     * survive, so the pack only adds its own id. It never replaces vanilla's contents either.
     */
    public static String enchantTag(String tag, boolean empty) {
        String values = empty ? "[]" : "[" + Json.quote(ENCHANT_KEY) + "]";
        return "{\"replace\":false,\"values\":" + values + "}";
    }

    /**
     * Writes the pack, touching only files whose bytes changed.
     *
     * <p>The running server already holds this pack, so blanking it out would be wrong; a file is
     * rewritten only when its content differs, which also keeps mtimes stable across restarts. Files
     * that are not part of the pack are left alone — this directory belongs to this plugin, and a
     * stray file a server owner put there by hand is not this code's business to delete.
     *
     * @param datapacksDir the world's {@code datapacks} directory
     * @return the pack directory that was written
     */
    public static Path install(GalewingConfig cfg, Path datapacksDir) throws IOException {        Path packDir = datapacksDir.resolve(PACK_NAME);
        Map<String, String> files = render(cfg);
        for (Map.Entry<String, String> e : files.entrySet()) {
            Path target = packDir.resolve(e.getKey());
            String content = e.getValue();
            if (Files.exists(target)
                    && Files.readString(target, StandardCharsets.UTF_8).equals(content)) {
                continue;
            }
            Files.createDirectories(target.getParent());
            Files.writeString(target, content, StandardCharsets.UTF_8);
        }
        return packDir;
    }

    /** Minimal JSON string quoting — the only values interpolated are ids and a display name. */
    static final class Json {
        private Json() {
        }

        static String quote(String raw) {
            StringBuilder sb = new StringBuilder(raw.length() + 2).append('"');
            for (int i = 0; i < raw.length(); i++) {
                char ch = raw.charAt(i);
                switch (ch) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (ch < 0x20) {
                            sb.append(String.format("\\u%04x", (int) ch));
                        } else {
                            sb.append(ch);
                        }
                    }
                }
            }
            return sb.append('"').toString();
        }
    }
}
