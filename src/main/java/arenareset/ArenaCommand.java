package arenareset;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

/** The /arena command and the selection wand. */
final class ArenaCommand implements TabExecutor, Listener {

    private static final List<String> ACTIONS = List.of(
            "wand", "pos1", "pos2", "create", "save", "reset", "start", "end", "set", "info", "list", "delete");
    private static final List<String> SETTINGS = List.of("timer", "reset-on-start", "clear-entities");

    private final ArenaManager manager;
    private final NamespacedKey wandKey;
    private final Map<UUID, Location[]> selections = new HashMap<>();

    ArenaCommand(Plugin plugin, ArenaManager manager) {
        this.manager = manager;
        this.wandKey = new NamespacedKey(plugin, "wand");
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
            String @NotNull [] args) {
        try {
            run(sender, args);
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            error(sender, e.getMessage());
        }
        return true;
    }

    private void run(CommandSender sender, String[] args) throws IOException {
        switch (args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT)) {
            case "wand" -> giveWand(player(sender));
            case "pos1" -> select(player(sender), 0, player(sender).getLocation());
            case "pos2" -> select(player(sender), 1, player(sender).getLocation());
            case "create" -> {
                String name = arg(args, 1, "/arena create <name>");
                if (manager.exists(name)) {
                    throw new IllegalArgumentException(
                            name + " already exists. Use /arena save " + name + " to update it, or delete it first");
                }
                save(sender, name, selection(player(sender)));
            }
            case "save" -> {
                Arena arena = manager.require(arg(args, 1, "/arena save <name>"));
                save(sender, arena.name, arena.region);
            }
            case "reset" -> {
                String name = arg(args, 1, "/arena reset <name|all>");
                if (name.equalsIgnoreCase("all")) {
                    manager.arenas().forEach(arena -> report(sender, arena, manager.reset(arena)));
                } else {
                    report(sender, name, manager.reset(name));
                }
            }
            case "start" -> {
                String name = arg(args, 1, "/arena start <name>");
                manager.startMatch(name);
                info(sender, name + " is now in use, its timer is paused");
            }
            case "end" -> {
                String name = arg(args, 1, "/arena end <name>");
                report(sender, name, manager.endMatch(name));
            }
            case "set" -> set(sender, args);
            case "info" -> describe(sender, manager.require(arg(args, 1, "/arena info <name>")));
            case "list" -> info(sender, manager.all().isEmpty() ? "No arenas yet"
                    : "Arenas: " + String.join(", ", manager.all().stream().map(a -> a.name).toList()));
            case "delete" -> {
                String name = arg(args, 1, "/arena delete <name>");
                manager.delete(name);
                info(sender, "Deleted " + name + " (the blocks in the world are untouched)");
            }
            default -> info(sender, "/arena <" + String.join("|", ACTIONS) + ">");
        }
    }

    private void save(CommandSender sender, String name, Region region) {
        info(sender, "Saving " + name + "...");
        manager.save(name, region).whenComplete((arena, e) -> {
            if (e != null) {
                error(sender, message(e));
            } else {
                info(sender, "Saved " + arena.name + " (" + arena.region.volume() + " blocks)");
            }
        });
    }

    private void report(CommandSender sender, String name, CompletableFuture<Integer> reset) {
        long start = System.currentTimeMillis();
        reset.whenComplete((count, e) -> {
            if (e != null) {
                error(sender, message(e));
            } else {
                info(sender, "Reset " + name + ": " + count + " blocks restored in "
                        + (System.currentTimeMillis() - start) + "ms");
            }
        });
    }

    private void set(CommandSender sender, String[] args) {
        String usage = "/arena set <name> <" + String.join("|", SETTINGS) + "> <value>";
        String name = manager.require(arg(args, 1, usage)).name;
        String setting = arg(args, 2, usage).toLowerCase(Locale.ROOT);
        String value = arg(args, 3, usage).toLowerCase(Locale.ROOT);
        switch (setting) {
            case "timer" -> manager.setTimer(name, seconds(value));
            case "reset-on-start", "clear-entities" -> {
                if (!value.equals("true") && !value.equals("false")) {
                    throw new IllegalArgumentException("Use true or false");
                }
                manager.settings.set(name, setting, Boolean.parseBoolean(value));
            }
            default -> throw new IllegalArgumentException(usage);
        }
        info(sender, name + ": " + setting + " set to " + value);
    }

    private static int seconds(String value) {
        if (value.equals("off")) {
            return 0;
        }
        try {
            int seconds = Integer.parseInt(value);
            if (seconds >= 0) {
                return seconds;
            }
        } catch (NumberFormatException ignored) {
            // falls through to the message below
        }
        throw new IllegalArgumentException("The timer is a number of seconds, or off");
    }

    private void describe(CommandSender sender, Arena arena) {
        Region r = arena.region;
        int timer = manager.settings.timer(arena.name);
        info(sender, arena.name + " in " + r.world() + ", " + r.minX() + " " + r.minY() + " " + r.minZ() + " to "
                + r.maxX() + " " + r.maxY() + " " + r.maxZ() + " (" + r.volume() + " blocks)");
        info(sender, "timer: " + (timer == 0 ? "off" : timer + "s")
                + ", reset-on-start: " + manager.settings.resetOnStart(arena.name)
                + ", clear-entities: " + manager.settings.clearEntities(arena.name)
                + ", in use: " + manager.isInUse(arena.name));
    }

    // ---- Selection ----

    private void giveWand(Player player) {
        ItemStack wand = new ItemStack(Material.BLAZE_ROD);
        wand.editMeta(meta -> {
            meta.displayName(Component.text("Arena Wand", NamedTextColor.GOLD));
            meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BOOLEAN, true);
        });
        player.getInventory().addItem(wand);
        info(player, "Left click a block for corner 1, right click for corner 2");
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        ItemStack item = event.getItem();
        if (item == null || item.getType() != Material.BLAZE_ROD || event.getClickedBlock() == null
                || event.getHand() != EquipmentSlot.HAND
                || !item.getItemMeta().getPersistentDataContainer().has(wandKey)
                || !event.getPlayer().hasPermission("arenareset.admin")) {
            return;
        }
        event.setCancelled(true);
        select(event.getPlayer(), event.getAction() == Action.LEFT_CLICK_BLOCK ? 0 : 1,
                event.getClickedBlock().getLocation());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        selections.remove(event.getPlayer().getUniqueId());
    }

    private void select(Player player, int corner, Location location) {
        selections.computeIfAbsent(player.getUniqueId(), id -> new Location[2])[corner] = location;
        info(player, "Corner " + (corner + 1) + " set to " + location.getBlockX() + " " + location.getBlockY() + " "
                + location.getBlockZ());
    }

    private Region selection(Player player) {
        Location[] corners = selections.get(player.getUniqueId());
        if (corners == null || corners[0] == null || corners[1] == null) {
            throw new IllegalStateException("Select both corners first with /arena wand, or /arena pos1 and pos2");
        }
        if (!corners[0].getWorld().equals(corners[1].getWorld())) {
            throw new IllegalStateException("Both corners must be in the same world");
        }
        return Region.between(corners[0], corners[1]);
    }

    // ---- Helpers ----

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
            String @NotNull [] args) {
        List<String> options = switch (args.length) {
            case 1 -> ACTIONS;
            case 2 -> List.of("wand", "pos1", "pos2", "create", "list").contains(args[0])
                    ? List.of() : manager.all().stream().map(a -> a.name).toList();
            case 3 -> args[0].equals("set") ? SETTINGS : List.of();
            case 4 -> !args[0].equals("set") ? List.of()
                    : args[2].equals("timer") ? List.of("off", "60", "300", "600") : List.of("true", "false");
            default -> List.of();
        };
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.startsWith(typed)).toList();
    }

    private static Player player(CommandSender sender) {
        if (sender instanceof Player player) {
            return player;
        }
        throw new IllegalStateException("Only a player can do that");
    }

    private static String arg(String[] args, int index, String usage) {
        if (args.length <= index) {
            throw new IllegalArgumentException("Usage: " + usage);
        }
        return args[index];
    }

    private static String message(Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private static void info(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.GREEN));
    }

    private static void error(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.RED));
    }
}
