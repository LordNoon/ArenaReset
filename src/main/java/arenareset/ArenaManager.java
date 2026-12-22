package arenareset;

import arenareset.api.ArenaResetApi;
import arenareset.api.ArenaResetEvent;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.plugin.Plugin;
import org.bukkit.structure.Structure;
import org.bukkit.util.BlockVector;

/** Saves and resets arenas. All state here is only touched from the main thread. */
final class ArenaManager implements ArenaResetApi {

    /** Lava, water or fire can move while a reset runs, so it re-checks until nothing differs. */
    private static final int MAX_PASSES = 5;
    /** Chunks handled at once per arena, so loading and snapshots cannot pile up on huge arenas. */
    private static final int LOADS_AT_ONCE = 32;
    private static final int CHUNKS_AT_ONCE = 128;
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,32}");

    final ArenaSettings settings;
    private final Plugin plugin;
    private final TickWorker worker;
    private final Path folder;
    private final long maxBlocks;
    private final ExecutorService async;

    private final Map<String, Arena> arenas = new TreeMap<>();
    private final Map<String, CompletableFuture<Integer>> resetting = new HashMap<>();
    /** Arenas asked to reset again while already resetting. */
    private final Set<String> again = new HashSet<>();
    private final Set<String> saving = new HashSet<>();
    private final Set<String> inUse = new HashSet<>();
    private final Map<String, Integer> elapsed = new HashMap<>();

    ArenaManager(Plugin plugin, TickWorker worker, long maxBlocks) {
        this.plugin = plugin;
        this.worker = worker;
        this.maxBlocks = maxBlocks;
        this.folder = plugin.getDataFolder().toPath().resolve("arenas");
        this.settings = new ArenaSettings(plugin);
        // A small fixed pool. The server's own async scheduler would start a thread per chunk on big arenas.
        this.async = Executors.newFixedThreadPool(2, task -> {
            Thread thread = new Thread(task, "ArenaReset");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY + 1);
            return thread;
        });
    }

    /** Lets a save that is being written finish, so a shutdown cannot lose it. */
    void close() {
        settings.save();
        async.shutdown();
        try {
            async.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void loadAll() throws IOException {
        Files.createDirectories(folder);
        warmUp();
        List<Path> files;
        try (Stream<Path> list = Files.list(folder)) {
            files = list.filter(f -> f.toString().endsWith(".arena")).toList();
        }
        for (Path file : files) {
            String name = file.getFileName().toString().replace(".arena", "");
            try {
                arenas.put(name, Arena.read(name, file));
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Could not load arena " + name, e);
            }
        }
        plugin.getLogger().info("Loaded " + arenas.size() + " arena(s)");
    }

    // ---- API ----

    @Override
    public Set<String> arenas() {
        return Set.copyOf(arenas.keySet());
    }

    @Override
    public boolean exists(String arena) {
        return arenas.containsKey(key(arena));
    }

    @Override
    public boolean isResetting(String arena) {
        return resetting.containsKey(key(arena));
    }

    @Override
    public boolean isInUse(String arena) {
        return inUse.contains(key(arena));
    }

    @Override
    public void startMatch(String arena) {
        inUse.add(require(arena).name);
    }

    @Override
    public CompletableFuture<Integer> endMatch(String arena) {
        requireMainThread();
        inUse.remove(key(arena));
        return reset(arena);
    }

    @Override
    public void setTimer(String arena, int seconds) {
        String name = require(arena).name;
        settings.set(name, "timer", Math.max(0, seconds));
        elapsed.remove(name);
    }

    @Override
    public CompletableFuture<Integer> reset(String arenaName) {
        Arena arena;
        World world;
        try {
            arena = require(arenaName);
            CompletableFuture<Integer> running = resetting.get(arena.name);
            if (running != null) {
                again.add(arena.name);
                return running.copy();
            }
            requireIdle(arena.name);
            world = requireWorld(arena.region);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return CompletableFuture.failedFuture(e);
        }

        CompletableFuture<Integer> result = new CompletableFuture<>();
        resetting.put(arena.name, result);
        elapsed.remove(arena.name);
        loadChunks(world, arena.region)
                .thenCompose(v -> restore(arena, world, 0))
                .whenComplete((count, error) -> {
                    resetting.remove(arena.name);
                    again.remove(arena.name);
                    releaseChunks(world, arena.region);
                    if (error != null) {
                        plugin.getLogger().log(Level.SEVERE, "Reset of arena " + arena.name + " failed", error);
                        result.completeExceptionally(error);
                    } else {
                        result.complete(count);
                        new ArenaResetEvent(arena.name, count).callEvent();
                    }
                });
        return result.copy();
    }

    // ---- Commands and timer ----

    Collection<Arena> all() {
        return arenas.values();
    }

    /** Saves what is in the region right now as the arena's original state. */
    CompletableFuture<Arena> save(String arenaName, Region selection) {
        String name = key(arenaName);
        World world;
        Region region;
        try {
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("Names can only use a-z, 0-9, _ and - (32 characters at most)");
            }
            requireIdle(name);
            world = requireWorld(selection);
            region = selection.clamp(world);
            if (region.volume() > maxBlocks) {
                throw new IllegalArgumentException("That is " + region.volume() + " blocks, the limit is " + maxBlocks);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            return CompletableFuture.failedFuture(e);
        }

        saving.add(name);
        Arena.Builder builder = new Arena.Builder(region);
        List<Block> tileBlocks = new ArrayList<>();
        List<Arena.Tile> tiles = new ArrayList<>();
        CompletableFuture<Arena> result = new CompletableFuture<>();
        loadChunks(world, region)
                .thenCompose(v -> forEachChunk(region, CHUNKS_AT_ONCE, (x, z) -> worker.call(() -> {
                    Chunk chunk = world.getChunkAt(x, z);
                    for (BlockState state : chunk.getTileEntities(
                            b -> region.contains(b.getX(), b.getY(), b.getZ()), false)) {
                        if (state.getType() == Material.MOVING_PISTON) {
                            throw new IllegalStateException("A piston is moving in the arena, try again in a second");
                        }
                        tileBlocks.add(state.getBlock());
                    }
                    return chunk.getChunkSnapshot(false, false, false);
                }).thenAcceptAsync(builder::add, async)))
                .thenCompose(v -> worker.each(tileBlocks.size(), i -> tiles.add(encode(tileBlocks.get(i)))))
                .thenApplyAsync(v -> {
                    Arena arena = builder.build(name, tiles);
                    try {
                        arena.write(file(name));
                    } catch (IOException e) {
                        throw new IllegalStateException("Could not write the arena file: " + e.getMessage(), e);
                    }
                    return arena;
                }, async)
                .whenComplete((arena, error) -> worker.call(() -> { // back to the main thread
                    saving.remove(name);
                    releaseChunks(world, region);
                    if (error != null) {
                        plugin.getLogger().log(Level.SEVERE, "Saving arena " + name + " failed", error);
                        result.completeExceptionally(error);
                    } else {
                        arenas.put(name, arena);
                        settings.addDefaults(name);
                        result.complete(arena);
                    }
                    return null;
                }));
        return result;
    }

    void delete(String arenaName) throws IOException {
        Arena arena = require(arenaName);
        requireIdle(arena.name);
        Files.deleteIfExists(file(arena.name));
        arenas.remove(arena.name);
        inUse.remove(arena.name);
        elapsed.remove(arena.name);
        settings.remove(arena.name);
    }

    /** Called once a second. */
    void tickTimers() {
        settings.save();
        for (String name : arenas.keySet()) {
            int timer = settings.timer(name);
            if (timer == 0 || inUse.contains(name) || resetting.containsKey(name) || saving.contains(name)) {
                continue;
            }
            if (Bukkit.getWorld(arenas.get(name).region.world()) != null
                    && elapsed.merge(name, 1, Integer::sum) >= timer) {
                reset(name);
            }
        }
    }

    void resetOnStart() {
        for (String name : arenas.keySet()) {
            if (settings.resetOnStart(name)) {
                reset(name).exceptionally(e -> {
                    plugin.getLogger().warning("Could not reset " + name + " on start: " + e.getMessage());
                    return 0;
                });
            }
        }
    }

    Arena require(String name) {
        requireMainThread();
        Arena arena = arenas.get(key(name));
        if (arena == null) {
            throw new IllegalArgumentException("There is no arena called " + name);
        }
        return arena;
    }

    // ---- Internals ----

    private interface ChunkTask {
        CompletableFuture<?> run(int chunkX, int chunkZ);
    }

    /** Runs the task for every chunk, a limited number at a time. The future completes on the main thread. */
    private CompletableFuture<Void> forEachChunk(Region region, int atOnce, ChunkTask task) {
        int[] progress = {0, 0}; // started, finished
        CompletableFuture<Void> done = new CompletableFuture<>();
        for (int i = 0; i < atOnce; i++) {
            nextChunk(region, task, progress, done);
        }
        return done;
    }

    private void nextChunk(Region region, ChunkTask task, int[] progress, CompletableFuture<Void> done) {
        int total = region.chunksX() * region.chunksZ();
        if (progress[0] == total || done.isDone()) {
            return;
        }
        int index = progress[0]++;
        task.run(region.minChunkX() + index / region.chunksZ(), region.minChunkZ() + index % region.chunksZ())
                .whenComplete((v, error) -> worker.call(() -> {
                    if (error != null) {
                        done.completeExceptionally(error);
                    } else if (++progress[1] == total) {
                        done.complete(null);
                    } else {
                        nextChunk(region, task, progress, done);
                    }
                    return null;
                }));
    }

    /** Loads the arena's chunks without blocking and keeps them loaded until released. */
    private CompletableFuture<Void> loadChunks(World world, Region region) {
        return forEachChunk(region, LOADS_AT_ONCE, (x, z) -> world.getChunkAtAsync(x, z)
                .orTimeout(30, TimeUnit.SECONDS) // never completes if the world unloads meanwhile
                .thenAccept(chunk -> world.addPluginChunkTicket(x, z, plugin)));
    }

    private void releaseChunks(World world, Region region) {
        for (int x = 0; x < region.chunksX(); x++) {
            for (int z = 0; z < region.chunksZ(); z++) {
                world.removePluginChunkTicket(region.minChunkX() + x, region.minChunkZ() + z, plugin);
            }
        }
    }

    private CompletableFuture<Integer> restore(Arena arena, World world, int total) {
        return restoreBlocks(arena, world, 1, total)
                .thenCompose(count -> restoreTiles(arena, world)
                        // Setting tile data can nudge the blocks around it, so check once more.
                        .thenCompose(v -> arena.tiles.isEmpty()
                                ? CompletableFuture.completedFuture(count)
                                : restoreBlocks(arena, world, 1, count)))
                .thenCompose(count -> again.remove(arena.name)
                        ? restore(arena, world, count)
                        : CompletableFuture.completedFuture(count));
    }

    /** Snapshot (main) -> compare (async) -> put back what differs (main), repeated until nothing differs. */
    private CompletableFuture<Integer> restoreBlocks(Arena arena, World world, int pass, int total) {
        if (settings.clearEntities(arena.name)) {
            clearEntities(world, arena.region);
        }
        int[] changed = {0};
        return forEachChunk(arena.region, CHUNKS_AT_ONCE, (x, z) -> worker
                .call(() -> world.getChunkAt(x, z).getChunkSnapshot(false, false, false))
                .thenApplyAsync(arena::diff, async)
                .thenCompose(positions -> worker.each(positions.length, i -> {
                    int position = positions[i];
                    world.getBlockAt((x << 4) + (position & 15), arena.yOf(position), (z << 4) + (position >> 4 & 15))
                            .setBlockData(arena.original(x, z, position), false);
                    changed[0]++;
                }))).thenCompose(v -> changed[0] == 0 || pass == MAX_PASSES
                ? CompletableFuture.completedFuture(total + changed[0])
                : restoreBlocks(arena, world, pass + 1, total + changed[0]));
    }

    /** Puts back chest contents, sign text and so on. Always done, as these can change without the block changing. */
    private CompletableFuture<Void> restoreTiles(Arena arena, World world) {
        return worker.each(arena.tiles.size(), i -> {
            Arena.Tile tile = arena.tiles.get(i);
            Block block = world.getBlockAt(tile.x(), tile.y(), tile.z());
            tile.state().copy(block.getLocation()).update(true, false);
            // Some blocks change state when their data is set (a lectern sends a pulse), so set that back.
            block.setBlockData(arena.original(tile), false);
            if (block.getState(false) instanceof Jukebox jukebox) {
                jukebox.stopPlaying(); // putting the disc back would otherwise start the music
            }
        });
    }

    /** The first structure the server decodes takes a few hundred ms, so get that over with during startup. */
    private static void warmUp() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Bukkit.getStructureManager().saveStructure(out, Bukkit.getStructureManager().createStructure());
        Bukkit.getStructureManager().loadStructure(new ByteArrayInputStream(out.toByteArray()));
    }

    private static Arena.Tile encode(Block block) throws IOException {
        Structure structure = Bukkit.getStructureManager().createStructure();
        structure.fill(block.getLocation(), new BlockVector(1, 1, 1), false);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Bukkit.getStructureManager().saveStructure(out, structure);
        return Arena.Tile.of(block.getX(), block.getY(), block.getZ(), out.toByteArray());
    }

    /** Removes match leftovers. Players, mobs, armour stands and item frames are left alone. */
    private static void clearEntities(World world, Region region) {
        for (Entity entity : world.getNearbyEntities(region.box(), e -> e instanceof Item
                || e instanceof Projectile || e instanceof TNTPrimed || e instanceof FallingBlock
                || e instanceof ExplosiveMinecart || e instanceof EnderCrystal
                || e instanceof ExperienceOrb || e instanceof AreaEffectCloud)) {
            entity.remove();
        }
    }

    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("ArenaReset must be called from the main thread");
        }
    }

    private void requireIdle(String name) {
        if (saving.contains(name)) {
            throw new IllegalStateException("Arena " + name + " is still being saved");
        }
        if (resetting.containsKey(name)) {
            throw new IllegalStateException("Arena " + name + " is resetting");
        }
    }

    private static World requireWorld(Region region) {
        World world = Bukkit.getWorld(region.world());
        if (world == null) {
            throw new IllegalStateException("World " + region.world() + " is not loaded");
        }
        return world;
    }

    private Path file(String name) {
        return folder.resolve(name + ".arena");
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
