package io.github.hittake.galewing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reload, end to end, against a real file on disk.
 *
 * <p>Reload is the path with the most failure modes and the least runtime feedback: the file is
 * edited by hand, often with a typo, at a moment when the server is live. It is therefore asserted
 * as a whole — read, validate, switch language — rather than as its pieces.
 */
class ConfigReloadTest {

    private final List<String> warnings = new ArrayList<>();
    private final Logger log = capture();

    private Logger capture() {
        Logger logger = Logger.getLogger("galewing-reload-" + System.nanoTime());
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

    private static Path write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private ConfigLoader.Loaded load(Path file) throws Exception {
        return ConfigLoader.load(file, getClass().getClassLoader(), log);
    }

    @Test
    void loadsLanguageAndConfigTogether() throws Exception {
        Path dir = Files.createTempDirectory("galewing-reload");
        Path file = write(dir.resolve("config.yml"), """
                language: vi
                combat:
                  damage-scale: 0.75
                """);
        ConfigLoader.Loaded loaded = load(file);

        assertEquals("vi", loaded.config().language());
        assertEquals(0.75, loaded.config().combat().damageScale());
        assertEquals("vi", loaded.messages().language());
        assertEquals("&cTúi đầy, Galewing đã rơi xuống đất.",
                loaded.messages().raw("sword.inventory-full"));
    }

    @Test
    void switchingLanguageOnReloadSwitchesMessages() throws Exception {
        Path dir = Files.createTempDirectory("galewing-reload");
        Path file = write(dir.resolve("config.yml"), "language: en\n");
        ConfigLoader.Loaded english = load(file);
        assertEquals("&cYour inventory is full — Galewing dropped at your feet.",
                english.messages().raw("sword.inventory-full"));

        write(file, "language: vi\n");
        ConfigLoader.Loaded vietnamese = load(file);
        assertEquals("&cTúi đầy, Galewing đã rơi xuống đất.",
                vietnamese.messages().raw("sword.inventory-full"));
        assertNotEquals(english.messages().raw("command.given"),
                vietnamese.messages().raw("command.given"));
    }

    @Test
    void syntaxErrorThrowsAndAppliesNothing() throws Exception {
        Path dir = Files.createTempDirectory("galewing-reload");
        Path file = write(dir.resolve("config.yml"), "language: vi\n");
        ConfigLoader.Loaded good = load(file);
        assertEquals("vi", good.messages().language());

        // A broken edit: the caller must keep the configuration already in force.
        write(file, "language: vi\ncombat: [\n");
        assertThrows(InvalidConfigurationException.class, () -> load(file));
    }

    @Test
    void unknownLanguageReloadsAsEnglishWithoutCrashing() throws Exception {
        Path dir = Files.createTempDirectory("galewing-reload");
        Path file = write(dir.resolve("config.yml"), "language: klingon\n");
        ConfigLoader.Loaded loaded = load(file);
        assertEquals("en", loaded.messages().language());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("klingon")), warnings.toString());
    }

    @Test
    void badValuesAreClampedAndReportedNotFatal() throws Exception {
        Path dir = Files.createTempDirectory("galewing-reload");
        Path file = write(dir.resolve("config.yml"), """
                trail:
                  spacing: 0
                flight:
                  speed: nope
                """);
        ConfigLoader.Loaded loaded = load(file);
        assertEquals(0.01, loaded.config().trail().spacing());
        assertEquals(1.6, loaded.config().flight().speed());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("trail.spacing")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("flight.speed")));
    }

    @Test
    void reloadAfterLanguageChangeAppliesToRunningBlade() throws Exception {
        Path dir = Files.createTempDirectory("galewing-reload");
        Path file = write(dir.resolve("config.yml"), "language: en\ncombat:\n  damage-scale: 0.5\n");
        ConfigLoader.Loaded first = load(file);

        Blade blade = new Blade(Stubs.plugin("galewing"), first.config(), first.messages(),
                id -> null, id -> null, (from, dir2, dist) -> false);
        assertEquals(0.5, blade.config().combat().damageScale());

        write(file, "language: vi\ncombat:\n  damage-scale: 0.25\n");
        ConfigLoader.Loaded second = load(file);
        blade.reconfigure(second.config(), second.messages());

        assertEquals(0.25, blade.config().combat().damageScale());
        assertEquals("vi", blade.config().language());
    }
}
