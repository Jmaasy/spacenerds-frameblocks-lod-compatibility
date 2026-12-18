package dev.jeffreymaas.fblodcompat;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

/**
 * Recognizes the SpaceNerds addon's lattice tower without a compile dependency on the addon: by registry name and
 * by its {@code group} block state property ({@code single}, or {@code g<size>_<u>_<v>} for a block of a 2x2 or
 * 3x3 tower, where {@code u} counts east and {@code v} south).
 */
public final class TowerBlocks
{
    private static final ResourceLocation TOWER_ID = ResourceLocation.fromNamespaceAndPath("fbspacenerds", "framed_lattice_tower");

    /** A tower block's place in its footprint */
    public record Placement(int size, int u, int v) { }

    private static volatile Block towerBlock;

    public static boolean isTower(BlockState state)
    {
        Block tower = towerBlock;
        if (tower == null)
        {
            tower = ForgeRegistries.BLOCKS.getValue(TOWER_ID);
            // Without the addon the registry hands back air, which is never a framed block anyway
            towerBlock = tower;
        }
        return state.getBlock() == tower && !state.isAir();
    }

    @Nullable
    public static Placement placement(BlockState state)
    {
        if (!isTower(state))
        {
            return null;
        }
        Property<?> group = state.getBlock().getStateDefinition().getProperty("group");
        if (group == null)
        {
            return null;
        }
        String name = valueName(group, state);
        if (name.equals("single"))
        {
            return new Placement(1, 0, 0);
        }
        String[] parts = name.substring(1).split("_");
        try
        {
            return new Placement(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static <T extends Comparable<T>> String valueName(Property<T> property, BlockState state)
    {
        return property.getName(state.getValue(property));
    }

    private TowerBlocks() { }
}
