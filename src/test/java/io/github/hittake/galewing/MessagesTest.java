package io.github.hittake.galewing;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The language file chain: parity between files, fallback to English, and reload switching.
 *
 * <p>The parity test is the important one. A new key added to {@code en.yml} and forgotten in
 * {@code vi.yml} is the most likely defect in this design; it is caught here instead of by a player
 * seeing an English line in a Vietnamese server.
 */
class MessagesTest {

    private final List<String> warnings = new ArrayList<>();
    private final Logger log = capture();

    private Logger capture() {
        Logger logger = Logger.getLogger("galewing-lang-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }

    private GalewingMessages messages(String language) {
        return GalewingMessages.load(language, getClass().getClassLoader(), log);
    }

    private Set<String> keySetOf(String resource) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertTrue(in != null, resource + " missing from the classpath");
            yaml.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }
        Set<String> keys = new TreeSet<>();
        for (String key : yaml.getKeys(true)) {
            if (!yaml.isConfigurationSection(key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    @Test
    void bothLanguageFilesAreBundled() throws Exception {
        assertTrue(getClass().getClassLoader().getResource("lang/en.yml") != null);
        assertTrue(getClass().getClassLoader().getResource("lang/vi.yml") != null);
    }

    @Test
    void englishAndVietnameseDefineTheSameKeys() throws Exception {
        Set<String> en = keySetOf("lang/en.yml");
        Set<String> vi = keySetOf("lang/vi.yml");
        assertFalse(en.isEmpty());
        assertEquals(en, vi, "lang/vi.yml must define exactly the keys of lang/en.yml");
    }

    @Test
    void noSectionSignAnywhereInLanguageFiles() throws Exception {
        for (String file : List.of("lang/en.yml", "lang/vi.yml")) {
            String text = new String(getClass().getClassLoader()
                    .getResourceAsStream(file).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(text.contains("§"), file + " must use & colour codes, not §");
        }
    }

    @Test
    void defaultLanguageIsEnglish() {
        assertEquals("en", messages("en").language());
        assertEquals("en", messages(null).language());
        assertEquals("en", messages("").language());
    }

    @Test
    void unknownLanguageFallsBackToEnglishAndWarns() {
        GalewingMessages m = messages("xx");
        assertEquals("en", m.language());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("xx")), warnings.toString());
        assertEquals("&aGave &e{player} &aa Galewing sword.", m.raw("command.given"));
    }

    @Test
    void vietnameseResolvesToVietnameseText() {
        GalewingMessages m = messages("vi");
        assertEquals("vi", m.language());
        assertEquals("&cTúi đầy, Galewing đã rơi xuống đất.", m.raw("sword.inventory-full"));
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void languageCodeIsCaseInsensitive() {
        assertEquals("vi", messages("VI").language());
        assertEquals("vi", messages(" Vi ").language());
    }

    @Test
    void missingKeyFallsBackToEnglishNotRawKey() {
        // A selected language that is missing a key the English file has. Nothing today ships such
        // a file, so the class loader is stubbed with a two-key English and a one-key Vietnamese;
        // this exercises the real fallback branch rather than a copy of it.
        ClassLoader stub = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                return switch (name) {
                    case "lang/en.yml" -> stream("a: 'from english'\nb: 'also english'\n");
                    case "lang/vi.yml" -> stream("a: 'tu tieng viet'\n");
                    default -> super.getResourceAsStream(name);
                };
            }

            private java.io.InputStream stream(String yaml) {
                return new java.io.ByteArrayInputStream(
                        yaml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        };
        GalewingMessages m = GalewingMessages.load("vi", stub, log);
        assertEquals("tu tieng viet", m.raw("a"));
        assertEquals("also english", m.raw("b"), "missing key must come from English");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("missing")), warnings.toString());
    }

    @Test
    void keyInNeitherFileReturnsTheKeyAndWarns() {
        GalewingMessages m = messages("en");
        String value = m.raw("no.such.key");
        assertEquals("no.such.key", value);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("no.such.key")), warnings.toString());
    }

    @Test
    void placeholdersAreReplaced() {
        GalewingMessages m = messages("en");
        assertEquals("Gave Steve a Galewing sword.",
                m.plain("command.given", "player", "Steve").replace("&a", "")
                        .replace("&e", ""));
    }

    @Test
    void componentCarriesColour() {
        GalewingMessages m = messages("en");
        String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                .plainText().serialize(m.component("sword.inventory-full"));
        assertTrue(plain.contains("Your inventory is full"), plain);
        assertFalse(plain.contains("&c"), "colour codes must be consumed, not printed: " + plain);
    }

    @Test
    void reloadSwitchesEnglishToVietnamese() {
        GalewingMessages english = messages("en");
        GalewingMessages vietnamese = messages("vi");
        assertEquals("&cYour inventory is full — Galewing dropped at your feet.",
                english.raw("sword.inventory-full"));
        assertEquals("&cTúi đầy, Galewing đã rơi xuống đất.",
                vietnamese.raw("sword.inventory-full"));
        assertNotEquals(english.raw("command.given"), vietnamese.raw("command.given"));
    }

    @Test
    void everyEnglishKeyIsNonBlank() {
        GalewingMessages m = messages("en");
        for (String key : m.keys()) {
            assertFalse(m.raw(key).isBlank(), "blank message: " + key);
        }
    }
}
