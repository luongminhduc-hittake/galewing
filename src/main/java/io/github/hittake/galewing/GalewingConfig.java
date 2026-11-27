package io.github.hittake.galewing;

import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Every tuning value, validated once at load and then read-only.
 *
 * <p>One class, one read: nothing else parses YAML. Validation never throws and never disables the
 * plugin — a value outside its range is clamped to the nearest valid one and a single warning names
 * the key, the value read and the value used. A player with a typo gets a working sword and one log
 * line, not a dead plugin and a blank search.
 *
 * <p>A syntax error in the file is the one case this class cannot absorb: it surfaces as
 * {@link org.bukkit.configuration.InvalidConfigurationException} from
 * {@link org.bukkit.configuration.file.YamlConfiguration#loadFromString}, and the caller keeps the
 * configuration already in force.
 */
public record GalewingConfig(
        String language,
        String displayName,
        Combat combat,
        Targeting targeting,
        Flight flight,
        Trail trail,
        Effects effects) {

    /** Activation, damage and rhythm. */
    public record Combat(
            int windupTicks,
            int lifetimeTicks,
            int strikeCooldownTicks,
            double damageScale,
            double playerBaseAttackDamage) {
    }

    /** Which entities the blade picks and how often the list is rebuilt. */
    public record Targeting(int radius, int rotationRefreshTicks, int detourRetryTicks) {
    }

    /** How the blade moves between ticks. */
    public record Flight(double speed, int pathRecomputeTicks, int noProgressTicks) {
    }

    /** Density and shape of the particle trail. */
    public record Trail(double spacing, double jumpMin, int jumpMaxPoints, double spread) {
    }

    /** Cosmetic particle and sound names, already resolved to registry ids. */
    public record Effects(
            String trailParticle,
            String impactParticle,
            String impactSound,
            List<String> launchSounds) {
    }

    /** The enchantment id as it appears in the registry and in the datapack. */
    public static final String ENCHANT_ID = "galewing";

    /** Ticks in one second, used only for the remarks in {@link #read}. */
    private static final String DEF_LANGUAGE = "en";
    private static final String DEF_DISPLAY_NAME = "Galewing";

    /**
     * Reads and validates the whole tree.
     *
     * @param section the loaded {@code config.yml}; never {@code null}
     * @param log     where the one-line warnings go
     */
    public static GalewingConfig read(ConfigurationSection section, Logger log) {
        Validator v = new Validator(section, log);

        String language = v.text("language", DEF_LANGUAGE);
        String displayName = v.text("enchant.display-name", DEF_DISPLAY_NAME);

        Combat combat = new Combat(
                v.integer("combat.windup-ticks", 30, 0, 200),
                v.integer("combat.lifetime-ticks", 600, 20, 24000),
                v.integer("combat.strike-cooldown-ticks", 5, 1, 100),
                v.decimal("combat.damage-scale", 0.5, 0.01, 10.0),
                v.decimal("combat.player-base-attack-damage", 1.0, 0.0, 100.0));

        Targeting targeting = new Targeting(
                v.number("targeting.radius", 16, 1, 64).intValue(),
                v.integer("targeting.rotation-refresh-ticks", 20, 1, 2400),
                v.integer("targeting.detour-retry-ticks", 10, 1, 2400));

        Flight flight = new Flight(
                v.decimal("flight.speed", 1.6, 0.01, 5.0),
                v.integer("flight.path-recompute-ticks", 5, 1, 200),
                v.integer("flight.no-progress-ticks", 20, 1, 6000));

        Trail trail = new Trail(
                v.decimal("trail.spacing", 0.35, 0.01, 4.0),
                v.decimal("trail.jump-min", 1.0, 0.0, 64.0),
                v.integer("trail.jump-max-points", 92, 1, 1000),
                v.decimal("trail.spread", 0.03, 0.0, 1.0));

        Effects effects = new Effects(
                v.text("effects.trail-particle", "END_ROD").toUpperCase(Locale.ROOT),
                v.text("effects.impact-particle", "SWEEP_ATTACK").toUpperCase(Locale.ROOT),
                v.text("effects.impact-sound", "ENTITY_DROWNED_SHOOT").toUpperCase(Locale.ROOT),
                v.textList("effects.launch-sounds", List.of(
                        "BLOCK_BEACON_DEACTIVATE",
                        "ENTITY_DROWNED_SHOOT",
                        "BLOCK_ENCHANTMENT_TABLE_USE",
                        "BLOCK_ENCHANTMENT_TABLE_USE",
                        "BLOCK_ENCHANTMENT_TABLE_USE")));

        return new GalewingConfig(language, displayName, combat, targeting, flight, trail, effects);
    }

    /** The name with no colour, for logs and for the datapack description. */
    public String plainDisplayName() {
        return displayName;
    }

    /**
     * Reads primitives and records one warning per bad value.
     *
     * <p>{@code FileConfiguration#getDouble} answers {@code 0.0} for a string that is not a number,
     * which would silently turn {@code speed: fast} into a stationary blade. Every getter therefore
     * checks {@link #raw} first and falls back to the default on a type mismatch.
     */
    private static final class Validator {
        private final ConfigurationSection section;
        private final Logger log;

        Validator(ConfigurationSection section, Logger log) {
            this.section = section;
            this.log = log;
        }

        private Object raw(String path) {
            return section == null ? null : section.get(path);
        }

        private boolean absent(String path) {
            return section == null || !section.isSet(path);
        }

        private void warn(String path, Object read, Object used, String why) {
            log.warning("config: " + path + " = " + read + " (" + why + ") — using " + used);
        }

        private void warnType(String path, Object read, Object used) {
            warn(path, read, used, "expected a number");
        }

        String text(String path, String def) {
            if (absent(path)) {
                return def;
            }
            Object value = raw(path);
            if (!(value instanceof String s) || s.isBlank()) {
                warn(path, value, def, "expected a non-empty string");
                return def;
            }
            return s;
        }

        /**
         * A list of strings. Duplicates are kept: the launch sound list plays its entries in order and
         * repeats the table sound three times, so de-duplicating would silently change the audio.
         */
        List<String> textList(String path, List<String> def) {
            if (absent(path)) {
                return def;
            }
            Object value = raw(path);
            if (!(value instanceof List<?> list)) {
                warn(path, value, def, "expected a list");
                return def;
            }
            List<String> out = new java.util.ArrayList<>();
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    out.add(s.toUpperCase(Locale.ROOT));
                }
            }
            if (out.isEmpty()) {
                warn(path, value, def, "list has no usable entry");
                return def;
            }
            return List.copyOf(out);
        }

        int integer(String path, int def, int min, int max) {
            return number(path, def, min, max).intValue();
        }

        /**
         * A double, with the range check that matters most: finiteness.
         *
         * <p>{@code Double.isFinite} is not optional here. NaN survives every comparison, so a NaN
         * speed passes {@code > 0} and {@code <= 5} both false-ways and reaches ceil/divide arithmetic
         * as a NaN. It is rejected like any other out-of-range value.
         */
        double decimal(String path, double def, double min, double max) {
            return number(path, def, min, max).doubleValue();
        }

        private Number number(String path, double def, double min, double max) {
            if (absent(path)) {
                return def;
            }
            Object value = raw(path);
            if (!(value instanceof Number n)) {
                warnType(path, value, def);
                return def;
            }
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                warn(path, value, def, "not a finite number");
                return def;
            }
            if (d < min) {
                warn(path, value, min, "below the minimum");
                return min;
            }
            if (d > max) {
                warn(path, value, max, "above the maximum");
                return max;
            }
            return n;
        }
    }
}
