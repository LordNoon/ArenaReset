package arenareset.api;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Get it with {@code Bukkit.getServicesManager().load(ArenaResetApi.class)}.
 * Call every method from the main thread. Futures also complete on the main thread.
 */
public interface ArenaResetApi {

    /** Names of all saved arenas. */
    Set<String> arenas();

    boolean exists(String arena);

    /**
     * Restores the arena to its saved state. The result is the number of blocks restored.
     * If the arena is already resetting, that reset checks everything again before it finishes.
     */
    CompletableFuture<Integer> reset(String arena);

    boolean isResetting(String arena);

    /** Flags the arena as in use, which pauses its reset timer. */
    void startMatch(String arena);

    /** Clears the in-use flag and resets the arena. */
    CompletableFuture<Integer> endMatch(String arena);

    boolean isInUse(String arena);

    /** Resets the arena every {@code seconds}, skipping while it is in use. 0 turns the timer off. */
    void setTimer(String arena, int seconds);
}
