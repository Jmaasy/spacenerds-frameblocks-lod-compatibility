package dev.jeffreymaas.fblodcompat.client;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import dev.jeffreymaas.fblodcompat.SlabLod;
import net.minecraft.core.BlockPos;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Turns a chunk's slabs and panels into DH boxes of their real shape. Boxes that span their block along x and
 * continue in the next block along x with the same shape and color are merged, so a slab floor costs a box per
 * row instead of one per slab.
 */
final class SlabBoxes
{
    private static final float PX = 1F / 16F;

    private static final Comparator<SlabStore.Slab> ROW_ORDER = Comparator
            .comparingInt((SlabStore.Slab s) -> BlockPos.getY(s.pos()))
            .thenComparingInt(SlabStore.Slab::box)
            .thenComparingInt(SlabStore.Slab::color)
            .thenComparingInt(s -> BlockPos.getZ(s.pos()))
            .thenComparingInt(s -> BlockPos.getX(s.pos()));

    static List<DhApiRenderableBox> build(List<SlabStore.Slab> slabs)
    {
        List<SlabStore.Slab> sorted = new ArrayList<>(slabs);
        sorted.sort(ROW_ORDER);
        List<DhApiRenderableBox> boxes = new ArrayList<>();
        int i = 0;
        while (i < sorted.size())
        {
            SlabStore.Slab first = sorted.get(i);
            int box = first.box();
            int x = BlockPos.getX(first.pos());
            int y = BlockPos.getY(first.pos());
            int z = BlockPos.getZ(first.pos());
            int xEnd = x;
            int j = i + 1;
            boolean spansX = SlabLod.boxCoordinate(box, 0) == 0 && SlabLod.boxCoordinate(box, 3) == 16;
            while (spansX && j < sorted.size())
            {
                SlabStore.Slab next = sorted.get(j);
                if (next.box() != box || next.color() != first.color() || BlockPos.getY(next.pos()) != y ||
                    BlockPos.getZ(next.pos()) != z || BlockPos.getX(next.pos()) != xEnd + 1)
                {
                    break;
                }
                xEnd++;
                j++;
            }
            boxes.add(new DhApiRenderableBox(
                    new DhApiVec3d(x + SlabLod.boxCoordinate(box, 0) * PX, y + SlabLod.boxCoordinate(box, 1) * PX, z + SlabLod.boxCoordinate(box, 2) * PX),
                    new DhApiVec3d(xEnd + SlabLod.boxCoordinate(box, 3) * PX, y + SlabLod.boxCoordinate(box, 4) * PX, z + SlabLod.boxCoordinate(box, 5) * PX),
                    new Color(first.color(), true),
                    EDhApiBlockMaterial.STONE
            ));
            i = j;
        }
        return boxes;
    }

    private SlabBoxes() { }
}
