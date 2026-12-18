package dev.jeffreymaas.fblodcompat.client;

import dev.jeffreymaas.fblodcompat.FBLodCompat;
import dev.jeffreymaas.fblodcompat.TowerBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;
import xfacthd.framedblocks.api.camo.CamoContainer;
import xfacthd.framedblocks.common.blockentity.FramedDoubleBlockEntity;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Every lattice tower block the player has seen in one level, with its camo colors, so towers can be drawn far
 * away in chunks that aren't loaded. Filled from chunks as they load and unload, saved in DH's folder for the
 * level (per world, or per server in multiplayer). Game thread only.
 */
final class TowerStore
{
    private static final String FILE_NAME = "fblodcompat_towers.dat";
    private static final int FORMAT = 1;

    /** A tower block: its place in the footprint and the colors of its two camos ({@code 0xRRGGBB}) */
    record Entry(int size, int u, int v, int postColor, int latticeColor) { }

    /** A tower's footprint: its north-west corner and width */
    record Footprint(int originX, int originZ, int size) { }

    private final Map<Long, Entry> entries = new HashMap<>();
    private final Map<Long, Set<Long>> byChunk = new HashMap<>();
    private final Map<Footprint, Set<Long>> byFootprint = new HashMap<>();
    private boolean dirty = false;

    /**
     * Replaces what's known about a chunk with its current tower blocks
     * @return The footprints whose blocks changed
     */
    Set<Footprint> scanChunk(Level level, LevelChunk chunk)
    {
        Map<Long, Entry> found = new HashMap<>();
        for (BlockEntity be : chunk.getBlockEntities().values())
        {
            BlockState state = be.getBlockState();
            TowerBlocks.Placement placement = TowerBlocks.placement(state);
            if (placement != null && be instanceof FramedDoubleBlockEntity framed)
            {
                BlockPos pos = be.getBlockPos();
                found.put(pos.asLong(), new Entry(
                        placement.size(), placement.u(), placement.v(),
                        colorOf(framed.getCamo(), level, pos),
                        colorOf(framed.getCamoTwo(), level, pos)
                ));
            }
        }

        Set<Footprint> changed = new HashSet<>();
        Set<Long> known = byChunk.getOrDefault(chunk.getPos().toLong(), Set.of());
        for (long pos : Set.copyOf(known))
        {
            if (!found.containsKey(pos))
            {
                changed.add(remove(pos));
            }
        }
        found.forEach((pos, entry) ->
        {
            if (!entry.equals(entries.get(pos)))
            {
                Entry old = entries.get(pos);
                if (old != null)
                {
                    changed.add(remove(pos));
                }
                put(pos, entry);
                changed.add(footprintOf(pos, entry));
            }
        });
        return changed;
    }

    /** An empty camo shows the frame, which is drawn in FramedBlocks' default wood color */
    private static int colorOf(CamoContainer camo, Level level, BlockPos pos)
    {
        return camo.isEmpty() ? 0x9C7A4E : CamoColors.colorOf(camo.getState(), level, pos);
    }

    private void put(long pos, Entry entry)
    {
        entries.put(pos, entry);
        long chunk = ChunkPos.asLong(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
        byChunk.computeIfAbsent(chunk, c -> new HashSet<>()).add(pos);
        byFootprint.computeIfAbsent(footprintOf(pos, entry), f -> new HashSet<>()).add(pos);
        dirty = true;
    }

    private Footprint remove(long pos)
    {
        Entry entry = entries.remove(pos);
        long chunk = ChunkPos.asLong(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
        Set<Long> inChunk = byChunk.get(chunk);
        if (inChunk != null && inChunk.remove(pos) && inChunk.isEmpty())
        {
            byChunk.remove(chunk);
        }
        Footprint footprint = footprintOf(pos, entry);
        Set<Long> inFootprint = byFootprint.get(footprint);
        if (inFootprint != null && inFootprint.remove(pos) && inFootprint.isEmpty())
        {
            byFootprint.remove(footprint);
        }
        dirty = true;
        return footprint;
    }

    /** u counts east, v south from the footprint's north-west corner */
    private static Footprint footprintOf(long pos, Entry entry)
    {
        return new Footprint(BlockPos.getX(pos) - entry.u(), BlockPos.getZ(pos) - entry.v(), entry.size());
    }

    /** The tower block at a world position, or null */
    @Nullable
    Entry entryAt(int x, int y, int z)
    {
        return entries.get(BlockPos.asLong(x, y, z));
    }

    Set<Footprint> footprints()
    {
        return byFootprint.keySet();
    }

    /** The levels a tower has blocks on; the block at the footprint's corner gives a level's colors if present */
    NavigableMap<Integer, Entry> levels(Footprint footprint)
    {
        NavigableMap<Integer, Entry> levels = new TreeMap<>();
        for (long pos : byFootprint.getOrDefault(footprint, Set.of()))
        {
            Entry entry = entries.get(pos);
            int y = BlockPos.getY(pos);
            if (!levels.containsKey(y) || (entry.u() == 0 && entry.v() == 0))
            {
                levels.put(y, entry);
            }
        }
        return levels;
    }

    void load(@Nullable File folder)
    {
        File file = file(folder);
        if (file == null || !file.isFile())
        {
            return;
        }
        try
        {
            CompoundTag root = NbtIo.readCompressed(file);
            ListTag list = root.getList("towers", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++)
            {
                CompoundTag tag = list.getCompound(i);
                long pos = tag.getLong("pos");
                // Blocks scanned this session are newer than the file
                if (!entries.containsKey(pos))
                {
                    put(pos, new Entry(tag.getByte("size"), tag.getByte("u"), tag.getByte("v"), tag.getInt("post"), tag.getInt("lattice")));
                }
            }
            dirty = false;
        }
        catch (IOException | RuntimeException e)
        {
            FBLodCompat.LOGGER.warn("Couldn't read the tower list {}", file, e);
        }
    }

    void saveIfDirty(@Nullable File folder)
    {
        File file = file(folder);
        if (!dirty || file == null)
        {
            return;
        }
        ListTag list = new ListTag();
        entries.forEach((pos, entry) ->
        {
            CompoundTag tag = new CompoundTag();
            tag.putLong("pos", pos);
            tag.putByte("size", (byte) entry.size());
            tag.putByte("u", (byte) entry.u());
            tag.putByte("v", (byte) entry.v());
            tag.putInt("post", entry.postColor());
            tag.putInt("lattice", entry.latticeColor());
            list.add(tag);
        });
        CompoundTag root = new CompoundTag();
        root.putInt("format", FORMAT);
        root.put("towers", list);
        try
        {
            File parent = file.getParentFile();
            if (parent != null)
            {
                parent.mkdirs();
            }
            File temp = new File(file.getPath() + ".tmp");
            NbtIo.writeCompressed(root, temp);
            if (file.exists() && !file.delete())
            {
                throw new IOException("Couldn't replace " + file);
            }
            if (!temp.renameTo(file))
            {
                throw new IOException("Couldn't move " + temp + " to " + file);
            }
            dirty = false;
        }
        catch (IOException e)
        {
            FBLodCompat.LOGGER.warn("Couldn't save the tower list {}", file, e);
        }
    }

    @Nullable
    private static File file(@Nullable File folder)
    {
        return folder == null ? null : new File(folder, FILE_NAME);
    }
}
