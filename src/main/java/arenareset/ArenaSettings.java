package arenareset;

import java.io.File;
import java.io.IOException;
import java.util.logging.Level;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

/** Per-arena settings, kept in arenas.yml. */
final class ArenaSettings {

    private final Plugin plugin;
    private final File file;
    private final YamlConfiguration yaml;
    private boolean changed;

    ArenaSettings(Plugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "arenas.yml");
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    /** Seconds between automatic resets, 0 for off. */
    int timer(String arena) {
        return Math.max(0, yaml.getInt(arena + ".timer", 0));
    }

    boolean resetOnStart(String arena) {
        return yaml.getBoolean(arena + ".reset-on-start", false);
    }

    boolean clearEntities(String arena) {
        return yaml.getBoolean(arena + ".clear-entities", true);
    }

    void set(String arena, String key, Object value) {
        yaml.set(arena + "." + key, value);
        changed = true;
    }

    void addDefaults(String arena) {
        if (!yaml.contains(arena)) {
            yaml.set(arena + ".timer", 0);
            yaml.set(arena + ".reset-on-start", false);
            yaml.set(arena + ".clear-entities", true);
            changed = true;
        }
    }

    void remove(String arena) {
        yaml.set(arena, null);
        changed = true;
    }

    /** Writes pending changes. Called once a second, so many changes at once cost a single write. */
    void save() {
        if (!changed) {
            return;
        }
        changed = false;
        try {
            yaml.save(file);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not save arenas.yml", e);
        }
    }
}
