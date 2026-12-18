package dev.jeffreymaas.fblodcompat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * What a lattice tower block becomes in DH's terrain, where every block is a full cube.
 * <p>
 * Where DH can draw extra objects, the client draws the tower as a steel frame (client.ClientTowers), so the
 * tower blocks become air. On macOS DH can't draw extra objects at all; there each tower block becomes the stained
 * glass closest in color to its camo (the post camo on corner columns, the brace camo elsewhere), which DH draws
 * see-through and colored, so the tower reads as a light colored lattice from far away.
 * <p>
 * This is decided while DH processes a chunk, the only place DH hands out real block positions; its color hooks
 * get the corner of a terrain section instead.
 */
public final class TowerLod
{
    /** DH skips all extra-object rendering (its "generic rendering") on macOS */
    public static final boolean GENERIC_RENDERING = !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");

    private static final Map<DyeColor, BlockState> GLASS = new EnumMap<>(DyeColor.class);

    /** @return The block DH should store for this tower block */
    static BlockState lodBlock(Level level, BlockPos pos, TowerBlocks.Placement placement)
    {
        if (GENERIC_RENDERING)
        {
            return Blocks.AIR.defaultBlockState();
        }
        int size = placement.size();
        boolean corner = (placement.u() == 0 || placement.u() == size - 1) && (placement.v() == 0 || placement.v() == size - 1);
        CamoLookup.Camos camos = CamoLookup.getCamos(level, pos);
        BlockState camo = null;
        if (camos != null)
        {
            camo = corner ? firstNonNull(camos.one(), camos.two()) : firstNonNull(camos.two(), camos.one());
        }
        int rgb = camo == null ? DyeColor.LIGHT_GRAY.getMapColor().col : mapColor(camo, level, pos);
        return glass(nearestDye(rgb));
    }

    @Nullable
    private static BlockState firstNonNull(@Nullable BlockState a, @Nullable BlockState b)
    {
        return a != null ? a : b;
    }

    private static int mapColor(BlockState state, Level level, BlockPos pos)
    {
        try
        {
            return state.getMapColor(level, pos).col;
        }
        catch (RuntimeException e)
        {
            return DyeColor.LIGHT_GRAY.getMapColor().col;
        }
    }

    private static DyeColor nearestDye(int rgb)
    {
        DyeColor best = DyeColor.LIGHT_GRAY;
        long bestDistance = Long.MAX_VALUE;
        for (DyeColor dye : DyeColor.values())
        {
            int other = dye.getMapColor().col;
            long dr = ((rgb >> 16) & 0xFF) - ((other >> 16) & 0xFF);
            long dg = ((rgb >> 8) & 0xFF) - ((other >> 8) & 0xFF);
            long db = (rgb & 0xFF) - (other & 0xFF);
            long distance = dr * dr + dg * dg + db * db;
            if (distance < bestDistance)
            {
                bestDistance = distance;
                best = dye;
            }
        }
        return best;
    }

    private static BlockState glass(DyeColor dye)
    {
        synchronized (GLASS)
        {
            return GLASS.computeIfAbsent(dye, d ->
            {
                Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.withDefaultNamespace(d.getName() + "_stained_glass"));
                return block == Blocks.AIR ? Blocks.GLASS.defaultBlockState() : block.defaultBlockState();
            });
        }
    }

    private TowerLod() { }
}
