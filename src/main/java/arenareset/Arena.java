package arenareset;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;

/**
 * The saved original of one arena. Immutable, so it can be compared against off the main thread.
 *
 * <p>Blocks are palette indexes in 16x16x16 sections; index 0 is air and an all-air section is null.
 */
final class Arena {

    /** A block with extra data (chest, sign, banner, ...), stored as a one-block structure. */
    record Tile(int x, int y, int z, byte[] data, BlockState state) {

        /** Main thread only. */
        static Tile of(int x, int y, int z, byte[] data) throws IOException {
            return new Tile(x, y, z, data, Bukkit.getStructureManager().loadStructure(new ByteArrayInputStream(data))
                    .getPalettes().getFirst().getBlocks().getFirst());
        }
    }

    private static final int FORMAT = 1;

    final String name;
    final Region region;
    final List<Tile> tiles;
    private final BlockData[] palette;
    private final char[][] sections;

    private Arena(String name, Region region, BlockData[] palette, char[][] sections, List<Tile> tiles) {
        this.name = name;
        this.region = region;
        this.palette = palette;
        this.sections = sections;
        this.tiles = tiles;
    }

    /** Collects chunk snapshots into an arena, so they do not all have to be in memory at once. Thread safe. */
    static final class Builder {
        private final Region region;
        private final Map<BlockData, Integer> ids = new HashMap<>();
        private final List<BlockData> palette = new ArrayList<>();
        private final char[][] sections;

        Builder(Region region) {
            this.region = region;
            this.sections = new char[region.chunksX() * region.chunksZ() * region.sections()][];
            idOf(Material.AIR.createBlockData());
        }

        private int idOf(BlockData data) {
            Integer id = ids.get(data);
            if (id == null) {
                id = palette.size();
                if (id > Character.MAX_VALUE) {
                    throw new IllegalStateException("Too many different block states in one arena");
                }
                ids.put(data, id);
                palette.add(data);
            }
            return id;
        }

        synchronized void add(ChunkSnapshot chunk) {
            int baseX = chunk.getX() << 4;
            int baseZ = chunk.getZ() << 4;
            for (int s = 0; s < region.sections(); s++) {
                int baseY = (region.minSection() + s) << 4;
                char[] section = new char[4096];
                boolean empty = true;
                for (int i = 0; i < 4096; i++) {
                    int x = i & 15;
                    int z = i >> 4 & 15;
                    int y = baseY + (i >> 8);
                    if (region.contains(baseX + x, y, baseZ + z) && chunk.getBlockType(x, y, z) != Material.AIR) {
                        section[i] = (char) idOf(chunk.getBlockData(x, y, z));
                        empty = false;
                    }
                }
                if (!empty) {
                    sections[sectionIndex(region, chunk.getX(), chunk.getZ(), s)] = section;
                }
            }
        }

        synchronized Arena build(String name, List<Tile> tiles) {
            return new Arena(name, region, palette.toArray(BlockData[]::new), sections, List.copyOf(tiles));
        }
    }

    private static int sectionIndex(Region region, int chunkX, int chunkZ, int section) {
        return ((chunkX - region.minChunkX()) * region.chunksZ() + chunkZ - region.minChunkZ()) * region.sections()
                + section;
    }

    /** Positions in this chunk that no longer match the original, for {@link #original}. Safe off the main thread. */
    int[] diff(ChunkSnapshot chunk) {
        int[] changed = new int[64];
        int count = 0;
        int baseX = chunk.getX() << 4;
        int baseZ = chunk.getZ() << 4;
        for (int s = 0; s < region.sections(); s++) {
            char[] section = sections[sectionIndex(region, chunk.getX(), chunk.getZ(), s)];
            int baseY = (region.minSection() + s) << 4;
            for (int i = 0; i < 4096; i++) {
                int x = i & 15;
                int z = i >> 4 & 15;
                int y = baseY + (i >> 8);
                if (!region.contains(baseX + x, y, baseZ + z)) {
                    continue;
                }
                int id = section == null ? 0 : section[i];
                Material current = chunk.getBlockType(x, y, z);
                boolean same = current == palette[id].getMaterial()
                        && (id == 0 || palette[id].equals(chunk.getBlockData(x, y, z)));
                if (!same) {
                    if (count == changed.length) {
                        changed = Arrays.copyOf(changed, count * 2);
                    }
                    changed[count++] = s << 12 | i;
                }
            }
        }
        return Arrays.copyOf(changed, count);
    }

    BlockData original(Tile tile) {
        int position = ((tile.y() >> 4) - region.minSection()) << 12 | (tile.y() & 15) << 8
                | (tile.z() & 15) << 4 | tile.x() & 15;
        return original(tile.x() >> 4, tile.z() >> 4, position);
    }

    BlockData original(int chunkX, int chunkZ, int position) {
        char[] section = sections[sectionIndex(region, chunkX, chunkZ, position >> 12)];
        return palette[section == null ? 0 : section[position & 4095]];
    }

    int yOf(int position) {
        return ((region.minSection() + (position >> 12)) << 4) + (position >> 8 & 15);
    }

    /** Writes to a temporary file first, so a crash can never leave a half-written arena. */
    void write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(temp)), 1 << 16))) {
            out.writeInt(FORMAT);
            out.writeUTF(region.world());
            for (int v : new int[] {region.minX(), region.minY(), region.minZ(),
                    region.maxX(), region.maxY(), region.maxZ()}) {
                out.writeInt(v);
            }
            out.writeInt(palette.length);
            for (BlockData data : palette) {
                out.writeUTF(data.getAsString());
            }
            for (char[] section : sections) {
                out.writeBoolean(section != null);
                if (section != null) {
                    for (char id : section) {
                        out.writeChar(id);
                    }
                }
            }
            out.writeInt(tiles.size());
            for (Tile tile : tiles) {
                out.writeInt(tile.x());
                out.writeInt(tile.y());
                out.writeInt(tile.z());
                out.writeInt(tile.data().length);
                out.write(tile.data());
            }
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Main thread only. */
    static Arena read(String name, Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file)), 1 << 16))) {
            if (in.readInt() != FORMAT) {
                throw new IOException("Unknown arena file format");
            }
            Region region = new Region(in.readUTF(), in.readInt(), in.readInt(), in.readInt(),
                    in.readInt(), in.readInt(), in.readInt());
            BlockData[] palette = new BlockData[in.readInt()];
            for (int i = 0; i < palette.length; i++) {
                palette[i] = Bukkit.createBlockData(in.readUTF());
            }
            char[][] sections = new char[region.chunksX() * region.chunksZ() * region.sections()][];
            for (int s = 0; s < sections.length; s++) {
                if (in.readBoolean()) {
                    sections[s] = new char[4096];
                    for (int i = 0; i < 4096; i++) {
                        sections[s][i] = in.readChar();
                    }
                }
            }
            int count = in.readInt();
            List<Tile> tiles = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                tiles.add(Tile.of(in.readInt(), in.readInt(), in.readInt(), in.readNBytes(in.readInt())));
            }
            return new Arena(name, region, palette, sections, List.copyOf(tiles));
        }
    }
}
