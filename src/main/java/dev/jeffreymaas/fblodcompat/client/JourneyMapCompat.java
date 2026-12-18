package dev.jeffreymaas.fblodcompat.client;

import dev.jeffreymaas.fblodcompat.FBLodCompat;
import journeymap.client.JourneymapClient;
import journeymap.client.mod.IBlockColorProxy;
import journeymap.client.mod.IModBlockHandler;
import journeymap.client.mod.ModBlockDelegate;
import journeymap.client.model.BlockMD;
import journeymap.client.model.ChunkMD;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import xfacthd.framedblocks.api.block.FramedBlockEntity;
import xfacthd.framedblocks.api.camo.CamoContainer;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Set;

/**
 * JourneyMap colors a framed block by its camo as a whole, so a grass camo (dirt on the inside, green only on top)
 * shows up brown. This gives framed blocks a color proxy that asks the block which camo is on its top side and uses
 * that camo's top face, tinted at the position (see {@link CamoColors}).
 * <p>
 * JourneyMap picks a handler per mod namespace from an internal map that it refills when it resets; the map is
 * swapped once for one that always answers for FramedBlocks and the addon. Only loaded when JourneyMap is present.
 */
public final class JourneyMapCompat
{
    private static final Set<String> DOMAINS = Set.of("framedblocks", "fbspacenerds");

    /** Answers for the framed namespaces whatever JourneyMap puts in or clears */
    private static final class Handlers extends HashMap<String, IModBlockHandler>
    {
        @Override
        public IModBlockHandler get(Object key)
        {
            return key instanceof String domain && DOMAINS.contains(domain) ? HANDLER : super.get(key);
        }
    }

    private static final IBlockColorProxy PROXY = new IBlockColorProxy()
    {
        @Override
        public int deriveBlockColor(BlockMD blockMD, ChunkMD chunkMD, BlockPos pos)
        {
            return ModBlockDelegate.INSTANCE.getDefaultBlockColorProxy().deriveBlockColor(blockMD, chunkMD, pos);
        }

        @Override
        public int getBlockColor(ChunkMD chunkMD, BlockMD blockMD, BlockPos pos)
        {
            try
            {
                LevelChunk chunk = chunkMD.getChunk();
                if (chunk != null && chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK) instanceof FramedBlockEntity framed)
                {
                    CamoContainer camo = framed.getCamo(Direction.UP);
                    if (!camo.isEmpty())
                    {
                        return CamoColors.colorOf(camo.getState(), chunkMD.getWorld(), pos);
                    }
                }
            }
            catch (RuntimeException ignored)
            {
                // JourneyMap's own color below
            }
            return ModBlockDelegate.INSTANCE.getDefaultBlockColorProxy().getBlockColor(chunkMD, blockMD, pos);
        }
    };

    private static final IModBlockHandler HANDLER = blockMD -> blockMD.setBlockColorProxy(PROXY);

    private static final int CHECK_INTERVAL_TICKS = 20;
    private static boolean done = false;
    private static int ticks = 0;

    /**
     * Installs the hook once JourneyMap has fully started. Touching JourneyMap's block registry before it has
     * loaded its settings breaks that registry for the rest of the game (its class fails to initialize), and with
     * it JourneyMap's mapping, so the hook waits for JourneyMap to say it's ready.
     */
    public static void register()
    {
        MinecraftForge.EVENT_BUS.addListener(JourneyMapCompat::onClientTick);
    }

    private static void onClientTick(TickEvent.ClientTickEvent event)
    {
        if (done || event.phase != TickEvent.Phase.END || ++ticks % CHECK_INTERVAL_TICKS != 0)
        {
            return;
        }
        try
        {
            JourneymapClient client = JourneymapClient.getInstance();
            if (client == null || !Boolean.TRUE.equals(client.isInitialized()) || client.getCoreProperties() == null)
            {
                return;
            }
        }
        catch (RuntimeException | LinkageError e)
        {
            done = true;
            FBLodCompat.LOGGER.warn("Couldn't check whether JourneyMap is ready, framed blocks keep JourneyMap's own colors", e);
            return;
        }
        done = true;
        install();
    }

    private static void install()
    {
        try
        {
            Field field = ModBlockDelegate.class.getDeclaredField("handlers");
            field.setAccessible(true);
            Object current = field.get(ModBlockDelegate.INSTANCE);
            if (current instanceof Handlers)
            {
                return;
            }
            Handlers handlers = new Handlers();
            if (current instanceof HashMap<?, ?> map)
            {
                map.forEach((key, value) -> handlers.put((String) key, (IModBlockHandler) value));
            }
            field.set(ModBlockDelegate.INSTANCE, handlers);
            FBLodCompat.LOGGER.info("JourneyMap: framed blocks are mapped by the top face of their camo");
        }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e)
        {
            FBLodCompat.LOGGER.warn("Couldn't hook into JourneyMap, framed blocks keep JourneyMap's own colors", e);
        }
    }

    private JourneyMapCompat() { }
}
