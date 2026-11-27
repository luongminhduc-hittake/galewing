package io.github.hittake.galewing;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Config defaults, clamping and the refusal to swallow a syntax error.
 *
 * <p>Every case runs {@link GalewingConfig#read} exactly as production does, against a real
 * {@link YamlConfiguration}; none of it needs a server.
 */
class GalewingConfigTest {

    private final List<String> warnings = new ArrayList<>();
    private final Logger log = capture();

    private Logger capture() {
        Logger logger = Logger.getLogger("galewing-test-" + System.nanoTime());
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

    private GalewingConfig read(String yaml) throws InvalidConfigurationException {
        YamlConfiguration c = new YamlConfiguration();
        c.loadFromString(yaml);
        return GalewingConfig.read(c, log);
    }

    @Test
    void emptyFileYieldsEveryDefault() throws Exception {
        GalewingConfig cfg = read("");
        assertEquals("en", cfg.language());
        assertEquals("Galewing", cfg.displayName());
        assertEquals(30, cfg.combat().windupTicks());
        assertEquals(600, cfg.combat().lifetimeTicks());
        assertEquals(5, cfg.combat().strikeCooldownTicks());
        assertEquals(0.5, cfg.combat().damageScale());
        assertEquals(1.0, cfg.combat().playerBaseAttackDamage());
        assertEquals(16, cfg.targeting().radius());
        assertEquals(20, cfg.targeting().rotationRefreshTicks());
        assertEquals(10, cfg.targeting().detourRetryTicks());
        assertEquals(1.6, cfg.flight().speed());
        assertEquals(5, cfg.flight().pathRecomputeTicks());
        assertEquals(20, cfg.flight().noProgressTicks());
        assertEquals(0.35, cfg.trail().spacing());
        assertEquals(1.0, cfg.trail().jumpMin());
        assertEquals(92, cfg.trail().jumpMaxPoints());
        assertEquals(0.03, cfg.trail().spread());
        assertEquals("END_ROD", cfg.effects().trailParticle());
        assertEquals("SWEEP_ATTACK", cfg.effects().impactParticle());
        assertEquals("ENTITY_DROWNED_SHOOT", cfg.effects().impactSound());
        assertEquals(5, cfg.effects().launchSounds().size());
        assertTrue(warnings.isEmpty(), "defaults must not warn: " + warnings);
    }

    @Test
    void bundledConfigFileParsesWithoutWarning() throws Exception {
        // The file shipped in the jar must be loadable as written, warning-free.
        YamlConfiguration c = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null, "config.yml missing from the classpath");
            c.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }
        GalewingConfig cfg = GalewingConfig.read(c, log);
        assertEquals("en", cfg.language());
        assertEquals("Galewing", cfg.displayName());
        assertTrue(warnings.isEmpty(), "shipped config must be valid: " + warnings);
    }

    @Test
    void trailSpacingZeroIsClampedNotDividedBy() throws Exception {
        GalewingConfig cfg = read("trail:\n  spacing: 0\n");
        // 0 is below the 0.01 floor: clamped, so ceil(dist / spacing) can never divide by zero.
        assertEquals(0.01, cfg.trail().spacing());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("trail.spacing")));
    }

    @Test
    void negativeDamageScaleFallsBackToHalf() throws Exception {
        GalewingConfig cfg = read("combat:\n  damage-scale: -1\n");
        assertEquals(0.01, cfg.combat().damageScale(),
                "a negative scale is clamped to the smallest positive factor, never zero");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("combat.damage-scale")));
    }

    @Test
    void nanSpeedFallsBackToDefault() throws Exception {
        GalewingConfig cfg = read("flight:\n  speed: .nan\n");
        assertEquals(1.6, cfg.flight().speed());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("flight.speed")));
    }

    @Test
    void stringWhereNumberExpectedFallsBackToDefault() throws Exception {
        // getDouble would answer 0.0 here and turn a live blade into a stationary one.
        GalewingConfig cfg = read("flight:\n  speed: fast\n");
        assertEquals(1.6, cfg.flight().speed());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("flight.speed")));
    }

    @Test
    void zeroStrikeCooldownIsRaisedToOne() throws Exception {
        assertEquals(1, read("combat:\n  strike-cooldown-ticks: 0\n").combat().strikeCooldownTicks());
    }

    @Test
    void windupAboveMaximumIsClamped() throws Exception {
        assertEquals(200, read("combat:\n  windup-ticks: 5000\n").combat().windupTicks());
    }

    @Test
    void lifetimeBelowMinimumIsClamped() throws Exception {
        assertEquals(20, read("combat:\n  lifetime-ticks: 3\n").combat().lifetimeTicks());
    }

    @Test
    void radiusIsClampedToSimulationDistance() throws Exception {
        assertEquals(64, read("targeting:\n  radius: 900\n").targeting().radius());
    }

    @Test
    void trailJumpMaxPointsIsCapped() throws Exception {
        assertEquals(1000,
                read("trail:\n  jump-max-points: 99999\n").trail().jumpMaxPoints());
    }

    @Test
    void blankDisplayNameFallsBack() throws Exception {
        assertEquals("Galewing", read("enchant:\n  display-name: ''\n").displayName());
    }

    @Test
    void displayNameFlowsThrough() throws Exception {
        assertEquals("Windfang", read("enchant:\n  display-name: Windfang\n").displayName());
    }

    @Test
    void launchSoundsAcceptList() throws Exception {
        GalewingConfig cfg = read("effects:\n  launch-sounds:\n    - BLOCK_ANVIL_USE\n");
        assertEquals(List.of("BLOCK_ANVIL_USE"), cfg.effects().launchSounds());
    }

    @Test
    void duplicateLaunchSoundsAreKept() throws Exception {
        // The shipped list plays the table sound three times; de-duplicating it would silently
        // change the launch audio.
        GalewingConfig cfg = read("""
                effects:
                  launch-sounds:
                    - BLOCK_BEACON_DEACTIVATE
                    - BLOCK_ENCHANTMENT_TABLE_USE
                    - BLOCK_ENCHANTMENT_TABLE_USE
                    - BLOCK_ENCHANTMENT_TABLE_USE
                """);
        assertEquals(4, cfg.effects().launchSounds().size());
        assertEquals(List.of("BLOCK_BEACON_DEACTIVATE", "BLOCK_ENCHANTMENT_TABLE_USE",
                "BLOCK_ENCHANTMENT_TABLE_USE", "BLOCK_ENCHANTMENT_TABLE_USE"),
                cfg.effects().launchSounds());
    }

    @Test
    void bundledLaunchSoundsKeepAllThreeRepeats() throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            c.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }
        GalewingConfig cfg = GalewingConfig.read(c, log);
        assertEquals(5, cfg.effects().launchSounds().size(),
                "deactivate, shoot, and the table sound three times");
    }

    @Test
    void brokenYamlThrowsInsteadOfBeingSwallowed() {
        YamlConfiguration c = new YamlConfiguration();
        assertThrows(InvalidConfigurationException.class, () -> c.loadFromString("trail: ["));
    }

    @Test
    void unknownLanguageIsKeptAndResolvedLater() throws Exception {
        // Config does not police the language list; the message loader falls back to English.
        assertEquals("xx", read("language: xx\n").language());
    }

    @Test
    void everyWarningNamesTheKeyAndTheValueUsed() throws Exception {
        read("trail:\n  spacing: -5\n");
        assertFalse(warnings.isEmpty());
        String w = warnings.getFirst();
        assertTrue(w.contains("trail.spacing"), w);
        assertTrue(w.contains("-5.0") || w.contains("-5"), w);
        assertTrue(w.contains("using"), w);
    }
}
