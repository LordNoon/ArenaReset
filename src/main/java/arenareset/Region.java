package arenareset;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.BoundingBox;

/** An inclusive block cuboid in a named world. */
record Region(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    static Region between(Location a, Location b) {
        return new Region(a.getWorld().getName(),
                Math.min(a.getBlockX(), b.getBlockX()),
                Math.min(a.getBlockY(), b.getBlockY()),
                Math.min(a.getBlockZ(), b.getBlockZ()),
                Math.max(a.getBlockX(), b.getBlockX()),
                Math.max(a.getBlockY(), b.getBlockY()),
                Math.max(a.getBlockZ(), b.getBlockZ()));
    }

    /** Cuts off anything above or below the world. */
    Region clamp(World world) {
        Region clamped = new Region(this.world, minX, Math.max(minY, world.getMinHeight()), minZ,
                maxX, Math.min(maxY, world.getMaxHeight() - 1), maxZ);
        if (clamped.minY > clamped.maxY) {
            throw new IllegalArgumentException("The selection is outside the world's height");
        }
        return clamped;
    }

    long volume() {
        return (maxX - minX + 1L) * (maxY - minY + 1L) * (maxZ - minZ + 1L);
    }

    BoundingBox box() {
        return new BoundingBox(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
    }

    boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    int minChunkX() {
        return minX >> 4;
    }

    int minChunkZ() {
        return minZ >> 4;
    }

    int minSection() {
        return minY >> 4;
    }

    int chunksX() {
        return (maxX >> 4) - minChunkX() + 1;
    }

    int chunksZ() {
        return (maxZ >> 4) - minChunkZ() + 1;
    }

    int sections() {
        return (maxY >> 4) - minSection() + 1;
    }
}
