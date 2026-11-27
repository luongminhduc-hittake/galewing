package io.github.hittake.galewing;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads {@code config.yml} and the language file as one unit.
 *
 * <p>Kept out of the plugin class so the whole load — including the case that matters most, a
 * syntax error in the file — is exercised by a test against a real file on disk. The plugin only
 * decides what to do with the result; it does not parse anything itself.
 *
 * <p>Reload semantics: a syntax error throws and nothing is applied, so the configuration already in
 * force keeps running. Any other problem is a clamped value with a warning, and the load succeeds.
 */
public final class ConfigLoader {

    private ConfigLoader() {
    }

    /** A validated configuration together with the messages that go with it. */
    public record Loaded(GalewingConfig config, GalewingMessages messages) {
    }

    /**
     * Reads {@code file} and its language.
     *
     * @throws InvalidConfigurationException when the YAML has a syntax error
     * @throws IOException                   when the file cannot be read at all
     */
    public static Loaded load(Path file, ClassLoader resources, Logger log)
            throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        GalewingConfig config = GalewingConfig.read(yaml, log);
        GalewingMessages messages =
                GalewingMessages.load(config.language(), resources, log);
        return new Loaded(config, messages);
    }
}
