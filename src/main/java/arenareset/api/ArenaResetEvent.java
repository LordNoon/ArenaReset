package arenareset.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/** Called on the main thread once an arena is fully restored and ready to use. */
public final class ArenaResetEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String arena;
    private final int blocksRestored;

    public ArenaResetEvent(String arena, int blocksRestored) {
        this.arena = arena;
        this.blocksRestored = blocksRestored;
    }

    public String getArena() {
        return arena;
    }

    public int getBlocksRestored() {
        return blocksRestored;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
