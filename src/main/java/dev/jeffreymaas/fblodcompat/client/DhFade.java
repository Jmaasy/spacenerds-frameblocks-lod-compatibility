package dev.jeffreymaas.fblodcompat.client;

import dev.jeffreymaas.fblodcompat.FBLodCompat;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;

import java.lang.reflect.Method;

/**
 * Where DH fades Minecraft's own blocks out in favor of its image, which our boxes are part of. DH (3.3) fades
 * vanilla out between 1.5x and 1.9x of (its near clip distance + 16 blocks); the near clip distance follows the
 * render distance, DH's overdraw prevention setting and how fast you move. Our boxes have to be on before that
 * fade starts, or the real block fades away with nothing behind it.
 * <p>
 * The near clip distance comes from DH's own {@code RenderUtil.getNearClipPlaneInBlocks()} (an internal method, so
 * looked up by name). Without it, Minecraft's fog start is used instead.
 */
final class DhFade
{
    private static final String RENDER_UTIL = "com.seibel.distanthorizons.core.util.RenderUtil";
    /** DH's vanilla fade starts at 1.5x of the near clip distance + 16 */
    private static final float FADE_START_FACTOR = 1.5F;
    private static final float NEAR_CLIP_OFFSET = 16F;

    private static Method nearClip;
    private static boolean lookupFailed = false;

    /** The horizontal distance in blocks from the camera beyond which the boxes have to be drawn */
    static double fadeStart()
    {
        Float clip = nearClipPlane();
        if (clip != null)
        {
            return (clip + NEAR_CLIP_OFFSET) * FADE_START_FACTOR;
        }
        double renderDistance = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
        return renderDistance - Mth.clamp(renderDistance / 10.0, 4.0, 64.0);
    }

    private static Float nearClipPlane()
    {
        if (lookupFailed)
        {
            return null;
        }
        try
        {
            if (nearClip == null)
            {
                nearClip = Class.forName(RENDER_UTIL).getMethod("getNearClipPlaneInBlocks");
            }
            return (Float) nearClip.invoke(null);
        }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e)
        {
            lookupFailed = true;
            FBLodCompat.LOGGER.warn("Couldn't read DH's fade distance, far boxes take over at Minecraft's fog instead", e);
            return null;
        }
    }

    private DhFade() { }
}
