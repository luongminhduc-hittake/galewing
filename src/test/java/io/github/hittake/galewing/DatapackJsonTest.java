package io.github.hittake.galewing;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The generated datapack: shape, values, and the tags that decide where the enchantment turns up.
 *
 * <p>Structure is checked by parsing the strings with Gson, not by comparing raw text — key order is
 * irrelevant, validity is not.
 */
class DatapackJsonTest {

    private static final Logger LOG = Logger.getLogger("galewing-datapack");

    private GalewingConfig config(String yaml) throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        c.loadFromString(yaml);
        return GalewingConfig.read(c, LOG);
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void renderProducesEveryFileOfThePack() {
        // pack.mcmeta + the enchantment + six vanilla tags = 8 files.
        var files = DatapackInstaller.render(configOrDefault());
        assertEquals(8, files.size(), files.keySet().toString());
        assertTrue(files.containsKey("pack.mcmeta"));
        assertTrue(files.containsKey("data/galewing/enchantment/galewing.json"));
        for (String tag : List.of("in_enchanting_table", "double_trade_price", "tradeable",
                "on_random_loot", "on_traded_equipment", "on_mob_spawn_equipment")) {
            assertTrue(files.containsKey("data/minecraft/tags/enchantment/" + tag + ".json"), tag);
        }
    }

    private GalewingConfig configOrDefault() {
        try {
            return config("");
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void everyFileIsValidJson() {
        for (var entry : DatapackInstaller.render(configOrDefault()).entrySet()) {
            String content = entry.getValue();
            if (entry.getKey().endsWith(".json") || entry.getKey().endsWith(".mcmeta")) {
                assertDoesNotThrowParse(content, entry.getKey());
            }
        }
    }

    private static void assertDoesNotThrowParse(String content, String path) {
        try {
            JsonParser.parseString(content);
        } catch (RuntimeException ex) {
            throw new AssertionError(path + " is not valid JSON: " + content, ex);
        }
    }

    @Test
    void enchantmentHasTheSchemaKeys() {
        JsonObject json = parse(DatapackInstaller.enchantJson(configOrDefault()));
        assertEquals("Galewing", json.getAsJsonObject("description").get("text").getAsString());
        assertEquals("gold", json.getAsJsonObject("description").get("color").getAsString(),
                "tooltip colour is gold");
        assertEquals("#minecraft:swords", json.get("supported_items").getAsString(),
                "supported_items must be one tag id, never a list holding a #tag");
        assertEquals(1, json.get("max_level").getAsInt());
        assertTrue(json.has("weight"));
        assertTrue(json.has("min_cost"));
        assertTrue(json.has("max_cost"));
        assertTrue(json.has("anvil_cost"));
        JsonArray slots = json.getAsJsonArray("slots");
        assertEquals(1, slots.size());
        assertEquals("mainhand", slots.get(0).getAsString());
        assertTrue(json.getAsJsonObject("effects").isEmpty(), "effects stays empty");
    }

    @Test
    void costFieldsHaveTheVanillaShape() {
        JsonObject json = parse(DatapackInstaller.enchantJson(configOrDefault()));
        JsonObject min = json.getAsJsonObject("min_cost");
        JsonObject max = json.getAsJsonObject("max_cost");
        assertEquals(DatapackInstaller.MIN_COST, min.get("base").getAsInt());
        assertEquals(0, min.get("per_level_above_first").getAsInt());
        assertEquals(DatapackInstaller.MAX_COST, max.get("base").getAsInt());
        assertEquals(0, max.get("per_level_above_first").getAsInt());
        assertEquals(DatapackInstaller.ANVIL_COST, json.get("anvil_cost").getAsInt());
        assertEquals(DatapackInstaller.WEIGHT, json.get("weight").getAsInt());
    }

    @Test
    void noFieldOutsideTheVanillaSchema() {
        // cost / trade-price came from the old engine's YAML and are not part of the vanilla
        // enchantment schema: one is expressed as min_cost/max_cost, the other does not exist.
        JsonObject json = parse(DatapackInstaller.enchantJson(configOrDefault()));
        assertFalse(json.has("cost"), "engine-only field must not be written");
        assertFalse(json.has("trade-price"), "engine-only field must not be written");
        assertFalse(json.has("trade_price"));
        assertFalse(json.has("exclusive_set"), "no conflicts are declared");
        assertFalse(json.has("enabled"));
        assertFalse(json.has("name"));
        assertFalse(json.has("description_string"));
    }

    @Test
    void inEnchantingTableContainsTheIdAndDoesNotReplace() {
        JsonObject json = parse(DatapackInstaller.render(configOrDefault())
                .get("data/minecraft/tags/enchantment/in_enchanting_table.json"));
        assertFalse(json.get("replace").getAsBoolean(),
                "replace=false keeps other plugins' enchantments in the tag");
        JsonArray values = json.getAsJsonArray("values");
        assertEquals(1, values.size());
        assertEquals("galewing:galewing", values.get(0).getAsString());
    }

    @Test
    void mobSpawnEquipmentTagIsEmpty() {
        JsonObject json = parse(DatapackInstaller.render(configOrDefault())
                .get("data/minecraft/tags/enchantment/on_mob_spawn_equipment.json"));
        assertEquals(0, json.getAsJsonArray("values").size(), "mobs must never carry the blade");
        assertFalse(json.get("replace").getAsBoolean());
    }

    @Test
    void everyFilledTagCarriesTheId() {
        var files = DatapackInstaller.render(configOrDefault());
        for (String tag : List.of("in_enchanting_table", "double_trade_price", "tradeable",
                "on_random_loot", "on_traded_equipment")) {
            JsonObject json = parse(files.get("data/minecraft/tags/enchantment/" + tag + ".json"));
            assertEquals("galewing:galewing",
                    json.getAsJsonArray("values").get(0).getAsString(), tag);
        }
    }

    @Test
    void packMcmetaCarriesTheDataPackFormat() {
        JsonObject json = parse(DatapackInstaller.packMcmeta());
        assertEquals(121, json.getAsJsonObject("pack").get("min_format").getAsInt());
        assertEquals(121, json.getAsJsonObject("pack").get("max_format").getAsInt());
    }

    @Test
    void displayNameFlowsFromConfigIntoJson() throws Exception {
        String changed = DatapackInstaller.enchantJson(config("enchant:\n  display-name: Windfang\n"));
        JsonObject json = parse(changed);
        assertEquals("Windfang", json.getAsJsonObject("description").get("text").getAsString());
        assertNotEquals(DatapackInstaller.enchantJson(configOrDefault()), changed);
    }

    @Test
    void displayNameIsEscaped() throws Exception {
        String json = DatapackInstaller.enchantJson(
                config("enchant:\n  display-name: \"a \\\"quoted\\\" name\"\n"));
        assertTrue(json.contains("\\\"quoted\\\""), json);
        JsonParser.parseString(json);
    }

    @Test
    void installWritesThePackAndDoesNotRewriteUnchangedFiles() throws Exception {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("galewing-pack");
        try {
            java.nio.file.Path dir = root.resolve("world").resolve("datapacks");
            java.nio.file.Path pack = DatapackInstaller.install(configOrDefault(), dir);
            assertEquals(dir.resolve("galewing"), pack);
            for (String relative : DatapackInstaller.render(configOrDefault()).keySet()) {
                assertTrue(java.nio.file.Files.isRegularFile(pack.resolve(relative)), relative);
            }

            // A second install must not touch an unchanged file: same mtime and content.
            java.nio.file.Path meta = pack.resolve("pack.mcmeta");
            var before = java.nio.file.Files.getLastModifiedTime(meta);
            Thread.sleep(20);
            DatapackInstaller.install(configOrDefault(), dir);
            assertEquals(before, java.nio.file.Files.getLastModifiedTime(meta),
                    "an unchanged file must not be rewritten");

            // A stray file a server owner put there by hand must survive.
            java.nio.file.Path stray = pack.resolve("do-not-delete.txt");
            java.nio.file.Files.writeString(stray, "mine");
            DatapackInstaller.install(configOrDefault(), dir);
            assertTrue(java.nio.file.Files.exists(stray), "install must not delete foreign files");
        } finally {
            deleteRecursively(root);
        }
    }

    private static void deleteRecursively(java.nio.file.Path root) throws Exception {
        try (var walk = java.nio.file.Files.walk(root)) {
            List<java.nio.file.Path> paths = new ArrayList<>(walk.toList());
            java.util.Collections.reverse(paths);
            for (java.nio.file.Path p : paths) {
                java.nio.file.Files.deleteIfExists(p);
            }
        }
    }
}
