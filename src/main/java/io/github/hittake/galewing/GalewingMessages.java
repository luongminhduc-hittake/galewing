package io.github.hittake.galewing;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Chat text, loaded from {@code lang/<code>.yml} inside the jar.
 *
 * <p>English is the default and the fallback: {@code lang/en.yml} always ships, and any key missing
 * from the selected language is read from English. A player never sees a raw key or a
 * {@code NullPointerException} because a translator missed a line.
 *
 * <p>Colour codes are {@code &amp;} (the Bukkit convention) and are converted to a Component at the
 * point of display. Files never contain {@code §}.
 *
 * <p>This class is deliberately free of Bukkit server state: it reads resources from a class loader
 * and nothing else, so the fallback chain and the reload path are exercised by unit tests.
 */
public final class GalewingMessages {

    /** The language that always ships and always backs a missing key. */
    public static final String DEFAULT_LANGUAGE = "en";

    private static final LegacyComponentSerializer COLORS =
            LegacyComponentSerializer.legacyAmpersand();

    private final String language;
    private final Map<String, String> selected;
    private final Map<String, String> fallback;
    private final Logger log;

    private GalewingMessages(String language, Map<String, String> selected,
                             Map<String, String> fallback, Logger log) {
        this.language = language;
        this.selected = Map.copyOf(selected);
        this.fallback = Map.copyOf(fallback);
        this.log = log;
    }

    /**
     * Loads {@code requested}, falling back to English.
     *
     * <p>An unknown or unreadable language is not an error the server should die of: it logs one
     * warning naming the language and continues in English. That keeps a typo in {@code language:}
     * from taking the plugin down for every player.
     */
    public static GalewingMessages load(String requested, ClassLoader resources, Logger log) {
        String code = requested == null || requested.isBlank()
                ? DEFAULT_LANGUAGE : requested.trim().toLowerCase(java.util.Locale.ROOT);
        Map<String, String> english = readResource(resources, DEFAULT_LANGUAGE, log);

        if (code.equals(DEFAULT_LANGUAGE)) {
            return new GalewingMessages(DEFAULT_LANGUAGE, english, english, log);
        }

        Map<String, String> chosen = readResource(resources, code, log);
        if (chosen.isEmpty()) {
            log.warning("lang: no messages for language '" + code
                    + "' in the jar — using " + DEFAULT_LANGUAGE);
            return new GalewingMessages(DEFAULT_LANGUAGE, english, english, log);
        }
        reportMissing(chosen, english, code, log);
        return new GalewingMessages(code, chosen, english, log);
    }

    private static void reportMissing(Map<String, String> chosen, Map<String, String> english,
                                      String code, Logger log) {
        Set<String> missing = new TreeSet<>(english.keySet());
        missing.removeAll(chosen.keySet());
        if (!missing.isEmpty()) {
            log.warning("lang/" + code + ".yml is missing " + missing.size()
                    + " key(s), using English for them: " + missing);
        }
    }

    private static Map<String, String> readResource(ClassLoader resources, String code, Logger log) {
        String path = "lang/" + code + ".yml";
        try (InputStream in = resources.getResourceAsStream(path)) {
            if (in == null) {
                return Map.of();
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return flatten(yaml);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            log.warning("lang: cannot read " + path + " — " + ex.getMessage());
            return Map.of();
        }
    }

    /**
     * Flattens the nested tree to dotted keys, so {@code sword.inventory-full} works in the file as
     * a section. Scalars only; a section with no children contributes nothing.
     */
    private static Map<String, String> flatten(YamlConfiguration yaml) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : yaml.getKeys(true)) {
            if (yaml.isConfigurationSection(key)) {
                continue;
            }
            String value = yaml.getString(key);
            if (value != null && !value.isBlank()) {
                out.put(key, value);
            }
        }
        return out;
    }

    /** Language code actually in use. */
    public String language() {
        return language;
    }

    /** Every key this file defines, sorted. Used by the parity test. */
    public Set<String> keys() {
        return new TreeSet<>(selected.keySet());
    }

    /**
     * The sentence for {@code key}, as plain text with colour codes still in it.
     *
     * <p>A key present in neither file returns the key itself, not an empty string: an empty chat
     * line is invisible, while a key is searchable in a log and in the source. One warning names it.
     */
    public String raw(String key) {
        String value = selected.get(key);
        if (value != null) {
            return value;
        }
        value = fallback.get(key);
        if (value != null) {
            return value;
        }
        log.warning("lang: key '" + key + "' is in neither " + language + " nor "
                + DEFAULT_LANGUAGE);
        return key;
    }

    /** The sentence for {@code key} with {@code {name}} placeholders replaced, as a Component. */
    public Component component(String key, Object... placeholders) {
        return COLORS.deserialize(plain(key, placeholders));
    }

    /** Same as {@link #component}, without the colour conversion. */
    public String plain(String key, Object... placeholders) {
        String text = raw(key);
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            text = text.replace("{" + placeholders[i] + "}", String.valueOf(placeholders[i + 1]));
        }
        return text;
    }
}
