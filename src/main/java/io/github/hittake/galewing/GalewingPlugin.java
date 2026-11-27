package io.github.hittake.galewing;

import io.github.hittake.galewing.command.GalewingCommand;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Plugin entry point: load config and language, install the datapack, wire the listener and command.
 *
 * <p>Enable never aborts on a bad configuration value — clamped values with warnings keep the plugin
 * alive. A file that cannot be parsed at all is the one case that keeps the bundled defaults in
 * force, so the server still has a working plugin and one clear log line.
 */
public final class GalewingPlugin extends JavaPlugin {

    private Blade blade;
    private GalewingMessages messages;
    private GalewingConfig config;
    private EnchantRegistration registration;

    @Override
    public void onEnable() {
        Logger log = getLogger();
        saveDefaultConfig();

        config = bundledDefaults(log);
        messages = GalewingMessages.load(config.language(), getClassLoader(), log);
        try {
            ConfigLoader.Loaded loaded = ConfigLoader.load(configFile().toPath(), getClassLoader(), log);
            config = loaded.config();
            messages = loaded.messages();
        } catch (InvalidConfigurationException ex) {
            log.log(Level.SEVERE, "config.yml has a syntax error, using defaults: "
                    + ex.getMessage(), ex);
        } catch (IOException ex) {
            log.log(Level.SEVERE, "config.yml could not be read, using defaults", ex);
        }

        installDatapack(log);

        registration = new EnchantRegistration(this);
        blade = new Blade(this, config, messages);
        blade.startTicker();
        getServer().getPluginManager().registerEvents(new BladeListener(blade), this);

        PluginCommand command = getCommand("galewing");
        if (command != null) {
            command.setExecutor(new GalewingCommand(
                    registration, () -> messages, this::reload));
        } else {
            log.severe("command 'galewing' is missing from plugin.yml — give, book and reload are"
                    + " unavailable");
        }

        log.info("Galewing enabled — enchantment "
                + (registration.isRegistered() ? "registered" : "NOT registered yet (restart once)"));
    }

    /**
     * {@inheritDoc}
     *
     * <p>Cleans up in-flight swarms, which returns the sword to every online owner. Without it, a
     * plugin stopped mid-flight would leave a stand holding a sword nobody can recover, and the
     * original stranded in a PDC with no plugin left to read it.
     */
    @Override
    public void onDisable() {
        if (blade != null) {
            blade.cleanup();
        }
        getLogger().info("Galewing disabled");
    }

    /**
     * Reloads config.yml and the language, applying both only when the file parses.
     *
     * @return the language now in use
     * @throws GalewingCommand.ReloadException on a syntax error or an unreadable file; nothing is
     *                                        applied and the running configuration stays in force
     */
    private String reload() throws GalewingCommand.ReloadException {
        try {
            ConfigLoader.Loaded loaded =
                    ConfigLoader.load(configFile().toPath(), getClassLoader(), getLogger());
            config = loaded.config();
            messages = loaded.messages();
            blade.reconfigure(config, messages);
            installDatapack(getLogger());
            getLogger().info("Reloaded — language " + messages.language());
            return messages.language();
        } catch (InvalidConfigurationException ex) {
            throw new GalewingCommand.ReloadException("config.yml: " + ex.getMessage(), ex);
        } catch (IOException ex) {
            throw new GalewingCommand.ReloadException("config.yml cannot be read", ex);
        }
    }

    /**
     * The configuration from the file bundled in the jar, used as the starting point and as the
     * fallback when a file on disk cannot be parsed.
     */
    private GalewingConfig bundledDefaults(Logger log) {
        try (var in = getResource("config.yml")) {
            if (in == null) {
                log.warning("bundled config.yml is missing from the jar");
                return GalewingConfig.read(null, log);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            return GalewingConfig.read(yaml, log);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            log.log(Level.WARNING, "cannot read the bundled config.yml, using code defaults", ex);
            return GalewingConfig.read(null, log);
        }
    }

    /**
     * Writes the datapack for every loaded world's container.
     *
     * <p>A write failure is logged and nothing else: the plugin still works through the PDC, only the
     * enchantment is missing from the table and the tooltip. That is the second reason the PDC is the
     * runtime source of truth.
     */
    private void installDatapack(Logger log) {
        Path container = getServer().getWorldContainer().toPath();
        if (getServer().getWorlds().isEmpty()) {
            log.warning("no world is loaded, so the datapack was not written");
            return;
        }
        Path worldDir = container.resolve(getServer().getWorlds().getFirst().getName());
        try {
            Path packDir = DatapackInstaller.install(config, worldDir.resolve("datapacks"));
            log.info("Enchant datapack written to " + packDir
                    + " — restart the server once to register the enchantment");
        } catch (IOException | RuntimeException ex) {
            log.log(Level.SEVERE, "could not write the enchant datapack to " + worldDir
                    + "/datapacks — the enchantment will be missing from the table and tooltips",
                    ex);
        }
    }

    private File configFile() {
        return new File(getDataFolder(), "config.yml");
    }
}
