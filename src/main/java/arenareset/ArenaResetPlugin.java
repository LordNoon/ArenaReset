package arenareset;

import arenareset.api.ArenaResetApi;
import java.io.IOException;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class ArenaResetPlugin extends JavaPlugin {

    private ArenaManager manager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        TickWorker worker = new TickWorker(getConfig().getDouble("max-ms-per-tick", 3));
        manager = new ArenaManager(this, worker, getConfig().getLong("max-arena-blocks", 20_000_000));
        try {
            manager.loadAll();
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the arenas folder", e);
        }

        ArenaCommand command = new ArenaCommand(this, manager);
        getCommand("arena").setExecutor(command);
        getCommand("arena").setTabCompleter(command);
        Bukkit.getPluginManager().registerEvents(command, this);
        Bukkit.getServicesManager().register(ArenaResetApi.class, manager, this, ServicePriority.Normal);

        Bukkit.getScheduler().runTaskTimer(this, worker, 1, 1);
        Bukkit.getScheduler().runTaskTimer(this, manager::tickTimers, 20, 20);
        Bukkit.getScheduler().runTask(this, manager::resetOnStart); // after every plugin has enabled
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            manager.close();
        }
    }
}
