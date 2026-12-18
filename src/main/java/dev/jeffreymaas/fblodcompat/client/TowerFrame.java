package dev.jeffreymaas.fblodcompat.client;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;

/**
 * Turns one tower (a footprint and the levels it has blocks on) into DH boxes: four corner posts, a beam on each
 * side at the bottom of every bay, and the X braces as staircases of small boxes (DH boxes can't be rotated).
 * <p>
 * Sizes follow the addon's TowerGeometry (posts {@code 2 * size} px, beams {@code 1 + size} px high, lattice
 * {@code size} px deep, braces about {@code 0.6 + size} px thick, bays as tall as the tower is wide), so the far
 * tower looks like the real one. Each part takes its colors from the tower block it lies in.
 */
final class TowerFrame
{
    private static final float PX = 1F / 16F;

    /** A tower block's colors at a world position, or null where there's none */
    @FunctionalInterface
    interface Blocks
    {
        @Nullable
        TowerStore.Entry at(int x, int y, int z);
    }

    static List<DhApiRenderableBox> build(TowerStore.Footprint footprint, NavigableMap<Integer, TowerStore.Entry> levels, Blocks blocks)
    {
        List<DhApiRenderableBox> boxes = new ArrayList<>();
        if (levels.isEmpty())
        {
            return boxes;
        }
        Frame frame = new Frame(footprint, levels, blocks, boxes);
        for (int corner = 0; corner < 4; corner++)
        {
            frame.addPost(corner);
        }
        for (int y : levels.keySet())
        {
            if (Math.floorMod(y, frame.size) != 0)
            {
                continue;
            }
            for (int side = 0; side < 4; side++)
            {
                frame.addSide(side, frame.postPx, frame.widthPx - frame.postPx, y * 16, y * 16 + frame.beamPx);
            }
            frame.addBraces(y);
        }
        return boxes;
    }

    /**
     * One tower being built. Every part takes its colors from the tower block it lies in, so a tower with
     * differently colored blocks looks the same far away as up close.
     */
    private static final class Frame
    {
        final int size;
        final int widthPx;
        final int postPx;
        final int beamPx;
        final int depthPx;
        final int x0;
        final int z0;
        final NavigableMap<Integer, TowerStore.Entry> levels;
        final Blocks blocks;
        final List<DhApiRenderableBox> boxes;

        Frame(TowerStore.Footprint footprint, NavigableMap<Integer, TowerStore.Entry> levels, Blocks blocks, List<DhApiRenderableBox> boxes)
        {
            size = footprint.size();
            widthPx = 16 * size;
            postPx = 2 * size;
            beamPx = 1 + size;
            depthPx = size;
            x0 = footprint.originX();
            z0 = footprint.originZ();
            this.levels = levels;
            this.blocks = blocks;
            this.boxes = boxes;
        }

        /** The tower block at (u, v) of the footprint on level y, or the level's colors if it isn't known */
        @Nullable
        TowerStore.Entry block(int u, int y, int v)
        {
            TowerStore.Entry entry = blocks.at(x0 + u, y, z0 + v);
            return entry != null ? entry : levels.get(y);
        }

        /** One box per run of levels with the same post color, in the corner block's own color */
        void addPost(int corner)
        {
            int u = (corner & 1) == 0 ? 0 : size - 1;
            int v = (corner & 2) == 0 ? 0 : size - 1;
            int xPx = (corner & 1) == 0 ? 0 : widthPx - postPx;
            int zPx = (corner & 2) == 0 ? 0 : widthPx - postPx;
            Integer runStart = null;
            int runColor = 0;
            int previous = Integer.MIN_VALUE;
            for (int y : levels.keySet())
            {
                TowerStore.Entry entry = block(u, y, v);
                if (entry == null)
                {
                    continue;
                }
                int color = entry.postColor();
                if (runStart != null && (y != previous + 1 || color != runColor))
                {
                    boxes.add(box(xPx, runStart * 16, zPx, xPx + postPx, (previous + 1) * 16, zPx + postPx, runColor));
                    runStart = null;
                }
                if (runStart == null)
                {
                    runStart = y;
                    runColor = color;
                }
                previous = y;
            }
            if (runStart != null)
            {
                boxes.add(box(xPx, runStart * 16, zPx, xPx + postPx, (previous + 1) * 16, zPx + postPx, runColor));
            }
        }

        /**
         * A strip on the outside of one side, {@code alongMin..alongMax} across the side (x on the north and south
         * sides, z on the west and east sides) and {@code yMin..yMax}, all in pixels from the footprint corner and
         * world y. Split at block borders, each piece in its block's brace color.
         */
        void addSide(int side, int alongMin, int alongMax, int yMinPx, int yMaxPx)
        {
            int y = Math.floorDiv(yMinPx, 16);
            for (int k = alongMin / 16; k <= (alongMax - 1) / 16; k++)
            {
                int from = Math.max(alongMin, 16 * k);
                int to = Math.min(alongMax, 16 * k + 16);
                if (from >= to)
                {
                    continue;
                }
                TowerStore.Entry entry = switch (side)
                {
                    case 0 -> block(k, y, 0);
                    case 1 -> block(k, y, size - 1);
                    case 2 -> block(0, y, k);
                    default -> block(size - 1, y, k);
                };
                if (entry == null)
                {
                    continue;
                }
                int color = entry.latticeColor();
                switch (side)
                {
                    case 0 -> boxes.add(box(from, yMinPx, 0, to, yMaxPx, depthPx, color));
                    case 1 -> boxes.add(box(from, yMinPx, widthPx - depthPx, to, yMaxPx, widthPx, color));
                    case 2 -> boxes.add(box(0, yMinPx, from, depthPx, yMaxPx, to, color));
                    default -> boxes.add(box(widthPx - depthPx, yMinPx, from, widthPx, yMaxPx, to, color));
                }
            }
        }

        /**
         * Both diagonals of the bay starting at {@code bayY} on all four sides, where the tower has blocks: one strip
         * per pixel row per diagonal, covering the same pixels as the addon's TowerGeometry (pixels within
         * {@code 0.3 + 0.5 * size} px of the diagonal, measured along the side)
         */
        void addBraces(int bayY)
        {
            double halfStroke = .3 + .5 * size;
            double span = widthPx - 2 * postPx;
            for (int row = beamPx; row < widthPx; row++)
            {
                if (!levels.containsKey(bayY + row / 16))
                {
                    continue;
                }
                double q = (row + .5 - beamPx) / (widthPx - beamPx);
                int yMinPx = bayY * 16 + row;
                for (double center : new double[] { postPx + q * span, postPx + (1 - q) * span })
                {
                    // Pixel columns whose center lies within halfStroke of the diagonal, between the posts
                    int first = Math.max(postPx, (int) Math.ceil(center - halfStroke - .5));
                    int last = Math.min(widthPx - postPx - 1, (int) Math.floor(center + halfStroke - .5));
                    if (first > last)
                    {
                        continue;
                    }
                    for (int side = 0; side < 4; side++)
                    {
                        addSide(side, first, last + 1, yMinPx, yMinPx + 1);
                    }
                }
            }
        }

        /** A box in pixels: x and z from the footprint corner, y from the world bottom (y * 16) */
        DhApiRenderableBox box(int xMin, int yMin, int zMin, int xMax, int yMax, int zMax, int rgb)
        {
            return TowerFrame.box(x0 + xMin * PX, yMin * PX, z0 + zMin * PX, x0 + xMax * PX, yMax * PX, z0 + zMax * PX, new Color(rgb));
        }
    }

    private static DhApiRenderableBox box(double x0, double y0, double z0, double x1, double y1, double z1, Color color)
    {
        return new DhApiRenderableBox(new DhApiVec3d(x0, y0, z0), new DhApiVec3d(x1, y1, z1), color, EDhApiBlockMaterial.METAL);
    }

    private TowerFrame() { }
}
