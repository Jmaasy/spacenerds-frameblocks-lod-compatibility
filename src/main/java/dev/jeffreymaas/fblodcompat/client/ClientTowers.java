package dev.jeffreymaas.fblodcompat.client;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderObjectFactory;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderRegister;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiWorldProxy;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeGenericRenderCleanupEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelUnloadEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import dev.jeffreymaas.fblodcompat.FBLodCompat;
import dev.jeffreymaas.fblodcompat.TowerLod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import org.lwjgl.opengl.GL11;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Draws lattice towers in the DH far terrain as real steel frames (DH box groups), instead of the solid columns
 * DH's terrain would make of them. Towers are remembered per level (see {@link TowerStore}), so they show up even
 * when their chunks aren't loaded. Within the vanilla render distance the frames are switched off: there the real
 * tower blocks are drawn. On macOS DH can't draw extra objects, so there the towers stay in DH's own terrain
 * (see {@link TowerLod}). Slabs and panels get the same treatment: boxes of their real shape far away (see {@link SlabStore}),
 * where DH can draw them. Game thread only, except the DH events which hop over to it.
 */
public final class ClientTowers
{
    private static final int SAVE_INTERVAL_TICKS = 1200;
    private static final int ATTACH_INTERVAL_TICKS = 20;

    private static final boolean GENERIC_RENDERING = TowerLod.GENERIC_RENDERING;

    /** One loaded client level: its towers, and once DH knows the level, its box groups */
    private static final class LevelTowers
    {
        final String dimension;
        final TowerStore store = new TowerStore();
        /** Loaded chunks, and whether each is past the handoff (see {@link #isFar}) */
        final Map<Long, Boolean> loadedChunks = new HashMap<>();
        final Map<TowerStore.Footprint, IDhApiRenderableBoxGroup> groups = new HashMap<>();
        final SlabStore slabs = new SlabStore();
        /** Per chunk: its opaque slab boxes and its see-through ones (glass), as separate groups */
        final Map<Long, List<IDhApiRenderableBoxGroup>> slabGroups = new HashMap<>();
        @Nullable IDhApiLevelWrapper dhLevel;
        @Nullable final File saveFolder;

        LevelTowers(ClientLevel level)
        {
            dimension = level.dimension().location().toString();
            saveFolder = saveFolder(dimension);
            store.load(saveFolder);
            if (GENERIC_RENDERING)
            {
                slabs.load(saveFolder);
            }
        }
    }

    /** Opaque boxes write depth, whatever a see-through group drawn before them left behind */
    private static final java.util.function.Consumer<DhApiRenderParam> DEPTH_WRITES_ON = param -> GL11.glDepthMask(true);

    private static final Map<ClientLevel, LevelTowers> LEVELS = new ConcurrentHashMap<>();
    private static int ticks = 0;
    /** DH's current fade start distance, refreshed every tick (see {@link DhFade}) */
    private static double fadeStart = Double.MAX_VALUE;

    public static void register()
    {
        MinecraftForge.EVENT_BUS.register(ClientTowers.class);
        FBLodCompat.LOGGER.info("Far lattice towers and half slabs: {}", GENERIC_RENDERING
                ? "drawn as steel frames"
                : "drawn in DH's terrain as stained glass (DH can't draw extra objects on macOS)");
        DhApi.events.bind(DhApiBeforeGenericRenderCleanupEvent.class, new DhApiBeforeGenericRenderCleanupEvent()
        {
            @Override
            public void beforeCleanup(DhApiEventParam<DhApiRenderParam> event)
            {
                GL11.glDepthMask(true);
            }
        });
        DhApi.events.bind(DhApiLevelUnloadEvent.class, new DhApiLevelUnloadEvent()
        {
            @Override
            public void onLevelUnload(DhApiEventParam<EventParam> event)
            {
                IDhApiLevelWrapper wrapper = event.value.levelWrapper;
                Minecraft.getInstance().execute(() -> guard("detach", () -> detach(wrapper)));
            }
        });
    }

    /**
     * Finds DH's level for a client level. In singleplayer DH may only hand out the server's level wrapper for a
     * dimension, so wrappers are matched by dimension name, preferring one wrapping the client level itself.
     */
    @Nullable
    private static IDhApiLevelWrapper findDhLevel(ClientLevel level)
    {
        IDhApiWorldProxy world = DhApi.Delayed.worldProxy;
        if (world == null || !world.worldLoaded())
        {
            return null;
        }
        // DH renders from its client level wrapper, but its API only lists the server's wrappers in singleplayer,
        // and boxes registered there never get drawn. The client wrapper is only reachable through DH internals.
        IDhApiLevelWrapper client = internalClientWrapper(level);
        if (client != null && client.getRenderRegister() != null)
        {
            return client;
        }
        String dimension = level.dimension().location().toString();
        IDhApiLevelWrapper match = null;
        for (IDhApiLevelWrapper wrapper : world.getAllLoadedLevelWrappers())
        {
            if (wrapper.getWrappedMcObject() == level)
            {
                return wrapper;
            }
            if (match == null && dimension.equals(wrapper.getDimensionName()))
            {
                match = wrapper;
            }
        }
        return match;
    }

    private static LevelTowers towers(ClientLevel level)
    {
        return LEVELS.computeIfAbsent(level, LevelTowers::new);
    }

    /**
     * {@code <game dir>/fblodcompat/<world or server>/<dimension>}. DH's own folders aren't usable: in
     * singleplayer the client level has none.
     */
    @Nullable
    private static File saveFolder(String dimension)
    {
        Minecraft mc = Minecraft.getInstance();
        String world;
        if (mc.getSingleplayerServer() != null)
        {
            world = "world_" + mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).normalize().getFileName();
        }
        else if (mc.getCurrentServer() != null)
        {
            world = "server_" + mc.getCurrentServer().ip;
        }
        else
        {
            return null;
        }
        return FMLPaths.GAMEDIR.get()
                .resolve(FBLodCompat.MOD_ID)
                .resolve(safeName(world))
                .resolve(safeName(dimension))
                .toFile();
    }

    private static String safeName(String name)
    {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static boolean internalLookupFailed = false;

    /** DH 3.3's {@code ClientLevelWrapper_forge.getWrapper(ClientLevel)} (the plain ClientLevelWrapper is DH's Fabric side) */
    @Nullable
    private static IDhApiLevelWrapper internalClientWrapper(ClientLevel level)
    {
        if (internalLookupFailed)
        {
            return null;
        }
        try
        {
            Object wrapper = Class.forName("com.seibel.distanthorizons.common.wrappers.world.ClientLevelWrapper_forge")
                    .getMethod("getWrapper", ClientLevel.class)
                    .invoke(null, level);
            return wrapper instanceof IDhApiLevelWrapper api ? api : null;
        }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e)
        {
            internalLookupFailed = true;
            FBLodCompat.LOGGER.warn("Couldn't get DH's client level, far towers may not be drawn (DH {})", DhApi.getModVersion(), e);
            return null;
        }
    }

    private static void attach(ClientLevel level, LevelTowers towers, IDhApiLevelWrapper wrapper)
    {
        if (wrapper.getRenderRegister() == null)
        {
            return;
        }
        towers.dhLevel = wrapper;
        for (TowerStore.Footprint footprint : Set.copyOf(towers.store.footprints()))
        {
            rebuild(level, towers, footprint);
        }
        for (long chunk : Set.copyOf(towers.slabs.chunks()))
        {
            rebuildSlabs(level, towers, chunk);
        }
        FBLodCompat.LOGGER.info("Attached to DH level {} ({}), saving towers in {}, drawing {} towers",
                wrapper.getDimensionName(), wrapper.getWrappedMcObject().getClass().getSimpleName(),
                towers.saveFolder, towers.groups.size());
    }

    private static void detach(IDhApiLevelWrapper wrapper)
    {
        for (LevelTowers towers : LEVELS.values())
        {
            if (towers.dhLevel == wrapper)
            {
                towers.store.saveIfDirty(towers.saveFolder);
                towers.slabs.saveIfDirty(towers.saveFolder);
                removeAllGroups(towers);
                towers.dhLevel = null;
            }
        }
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event)
    {
        guard("onChunkLoad", () -> onChunkLoadUnguarded(event));
    }

    private static void onChunkLoadUnguarded(ChunkEvent.Load event)
    {
        if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk)
        {
            LevelTowers towers = towers(level);
            ChunkPos pos = chunk.getPos();
            towers.loadedChunks.put(pos.toLong(), isFar(level, pos.getMinBlockX(), pos.getMinBlockZ(), pos.getMaxBlockX(), pos.getMaxBlockZ()));
            scan(level, towers, chunk);
        }
    }

    /** The last look at a chunk before it leaves: from now on it's drawn from what's stored */
    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event)
    {
        guard("onChunkUnload", () -> onChunkUnloadUnguarded(event));
    }

    private static void onChunkUnloadUnguarded(ChunkEvent.Unload event)
    {
        if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk)
        {
            LevelTowers towers = towers(level);
            towers.loadedChunks.remove(chunk.getPos().toLong());
            scan(level, towers, chunk);
        }
    }

    /**
     * Load the stored towers as soon as the level exists: DH starts coloring the far terrain right away, and a
     * tower it colors before its camo colors are known stays wooden until DH happens to rebuild that area
     */
    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event)
    {
        guard("onLevelLoad", () -> onLevelLoadUnguarded(event));
    }

    private static void onLevelLoadUnguarded(LevelEvent.Load event)
    {
        if (event.getLevel() instanceof ClientLevel level)
        {
            towers(level);
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event)
    {
        guard("onLevelUnload", () -> onLevelUnloadUnguarded(event));
    }

    private static void onLevelUnloadUnguarded(LevelEvent.Unload event)
    {
        if (!(event.getLevel() instanceof ClientLevel level))
        {
            return;
        }
        LevelTowers towers = LEVELS.remove(level);
        if (towers == null)
        {
            return;
        }
        // Chunks still loaded at this point don't get an unload event of their own
        for (long chunkKey : towers.loadedChunks.keySet())
        {
            if (level.getChunk(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey), ChunkStatus.FULL, false) instanceof LevelChunk chunk)
            {
                towers.store.scanChunk(level, chunk);
                if (GENERIC_RENDERING)
                {
                    towers.slabs.scanChunk(level, chunk);
                }
            }
        }
        towers.store.saveIfDirty(towers.saveFolder);
        towers.slabs.saveIfDirty(towers.saveFolder);
        removeAllGroups(towers);
    }

    private static void scan(ClientLevel level, LevelTowers towers, LevelChunk chunk)
    {
        try
        {
            Set<TowerStore.Footprint> changed = towers.store.scanChunk(level, chunk);
            if (!changed.isEmpty() && towers.dhLevel == null)
            {
                FBLodCompat.LOGGER.debug("Tower blocks changed in chunk {}, waiting for DH to know the level", chunk.getPos());
            }
            for (TowerStore.Footprint footprint : changed)
            {
                rebuild(level, towers, footprint);
            }
            if (GENERIC_RENDERING && towers.slabs.scanChunk(level, chunk))
            {
                rebuildSlabs(level, towers, chunk.getPos().toLong());
            }
        }
        catch (RuntimeException e)
        {
            FBLodCompat.LOGGER.warn("Couldn't scan chunk {} for lattice towers", chunk.getPos(), e);
        }
    }

    /** Replaces a tower's box group with one built from what's stored now */
    private static void rebuild(ClientLevel level, LevelTowers towers, TowerStore.Footprint footprint)
    {
        IDhApiCustomRenderRegister register = register(towers);
        IDhApiRenderableBoxGroup old = towers.groups.remove(footprint);
        if (register == null)
        {
            return;
        }
        if (old != null)
        {
            register.remove(old.getId());
        }
        IDhApiCustomRenderObjectFactory factory = DhApi.Delayed.customRenderObjectFactory;
        List<DhApiRenderableBox> boxes = TowerFrame.build(footprint, towers.store.levels(footprint), towers.store::entryAt);
        if (factory == null || boxes.isEmpty())
        {
            return;
        }
        String id = String.format(Locale.ROOT, "%s:tower_%d_%d_%d", FBLodCompat.MOD_ID, footprint.originX(), footprint.originZ(), footprint.size());
        IDhApiRenderableBoxGroup group = factory.createAbsolutePositionedGroup(id, boxes);
        group.setPreRenderFunc(DEPTH_WRITES_ON);
        group.setActive(isFar(level, footprint));
        register.add(group);
        towers.groups.put(footprint, group);
        FBLodCompat.LOGGER.info("Tower at {} {} ({}x{}): {} levels, {} boxes, {}", footprint.originX(), footprint.originZ(),
                footprint.size(), footprint.size(), towers.store.levels(footprint).size(), boxes.size(),
                group.isActive() ? "drawn by DH" : "near, real blocks drawn");
    }

    /** Replaces a chunk's slab box group with one built from what's stored now */
    private static void rebuildSlabs(ClientLevel level, LevelTowers towers, long chunk)
    {
        IDhApiCustomRenderRegister register = register(towers);
        List<IDhApiRenderableBoxGroup> old = towers.slabGroups.remove(chunk);
        if (register == null)
        {
            return;
        }
        if (old != null)
        {
            old.forEach(group -> register.remove(group.getId()));
        }
        IDhApiCustomRenderObjectFactory factory = DhApi.Delayed.customRenderObjectFactory;
        List<DhApiRenderableBox> boxes = SlabBoxes.build(towers.slabs.slabs(chunk));
        if (factory == null || boxes.isEmpty())
        {
            return;
        }
        List<DhApiRenderableBox> opaque = boxes.stream().filter(box -> box.color.getAlpha() == 255).toList();
        List<DhApiRenderableBox> seeThrough = boxes.stream().filter(box -> box.color.getAlpha() < 255).toList();
        int chunkX = ChunkPos.getX(chunk);
        int chunkZ = ChunkPos.getZ(chunk);
        boolean far = isFar(level, chunkX << 4, chunkZ << 4, (chunkX << 4) + 15, (chunkZ << 4) + 15);
        List<IDhApiRenderableBoxGroup> groups = new ArrayList<>(2);
        if (!opaque.isEmpty())
        {
            String id = String.format(Locale.ROOT, "%s:slabs_%d_%d", FBLodCompat.MOD_ID, chunkX, chunkZ);
            IDhApiRenderableBoxGroup group = factory.createAbsolutePositionedGroup(id, opaque);
            group.setPreRenderFunc(DEPTH_WRITES_ON);
            groups.add(group);
        }
        if (!seeThrough.isEmpty())
        {
            String id = String.format(Locale.ROOT, "%s:glass_%d_%d", FBLodCompat.MOD_ID, chunkX, chunkZ);
            IDhApiRenderableBoxGroup glass = factory.createAbsolutePositionedGroup(id, seeThrough);
            // See-through boxes must not hide what's behind them in the depth buffer: DH draws groups in no
            // particular order, so something behind the glass may only be drawn after it
            // (DH calls the pre-render hook even for groups it then skips without calling the post-render one, so
            // only an active group turns depth writes off, every opaque group turns them back on, and so does the
            // end of DH's box pass)
            glass.setPreRenderFunc(param ->
            {
                if (glass.isActive())
                {
                    GL11.glDepthMask(false);
                }
            });
            glass.setPostRenderFunc(param -> GL11.glDepthMask(true));
            groups.add(glass);
        }
        for (IDhApiRenderableBoxGroup group : groups)
        {
            group.setActive(far);
            register.add(group);
        }
        towers.slabGroups.put(chunk, groups);
    }

    /**
     * DH's box register for the level, or null while DH has no level or is tearing it down (when leaving a world DH
     * unloads its level before Minecraft does, and the register is gone by then)
     */
    @Nullable
    private static IDhApiCustomRenderRegister register(LevelTowers towers)
    {
        IDhApiLevelWrapper dhLevel = towers.dhLevel;
        if (dhLevel == null)
        {
            return null;
        }
        try
        {
            return dhLevel.getRenderRegister();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static void removeAllGroups(LevelTowers towers)
    {
        IDhApiCustomRenderRegister register = register(towers);
        if (register != null)
        {
            try
            {
                for (IDhApiRenderableBoxGroup group : towers.groups.values())
                {
                    register.remove(group.getId());
                }
                for (List<IDhApiRenderableBoxGroup> groups : towers.slabGroups.values())
                {
                    groups.forEach(group -> register.remove(group.getId()));
                }
            }
            catch (RuntimeException e)
            {
                FBLodCompat.LOGGER.debug("DH's box register went away while removing boxes", e);
            }
        }
        towers.groups.clear();
        towers.slabGroups.clear();
    }

    /**
     * Every tick: a loaded chunk that just crossed the handoff gets rescanned, so its towers and slabs are current
     * at the moment their boxes take over (newly built ones included); then every box group is switched on or off
     */
    private static void updateHandoff(ClientLevel level, LevelTowers towers)
    {
        for (Map.Entry<Long, Boolean> entry : towers.loadedChunks.entrySet())
        {
            long key = entry.getKey();
            int minX = ChunkPos.getX(key) << 4;
            int minZ = ChunkPos.getZ(key) << 4;
            boolean far = isFar(level, minX, minZ, minX + 15, minZ + 15);
            if (far && !entry.getValue() &&
                level.getChunk(ChunkPos.getX(key), ChunkPos.getZ(key), ChunkStatus.FULL, false) instanceof LevelChunk chunk)
            {
                scan(level, towers, chunk);
            }
            entry.setValue(far);
        }
        towers.slabGroups.forEach((chunk, groups) ->
        {
            int minX = ChunkPos.getX(chunk) << 4;
            int minZ = ChunkPos.getZ(chunk) << 4;
            boolean far = isFar(level, minX, minZ, minX + 15, minZ + 15);
            for (IDhApiRenderableBoxGroup group : groups)
            {
                if (group.isActive() != far)
                {
                    group.setActive(far);
                }
            }
        });
        towers.groups.forEach((footprint, group) ->
        {
            boolean far = isFar(level, footprint);
            if (group.isActive() != far)
            {
                group.setActive(far);
            }
        });
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event)
    {
        guard("onClientTick", () -> onClientTickUnguarded(event));
    }

    private static void onClientTickUnguarded(TickEvent.ClientTickEvent event)
    {
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }
        ticks++;
        if (GENERIC_RENDERING && ticks % ATTACH_INTERVAL_TICKS == 0)
        {
            LEVELS.forEach((level, towers) ->
            {
                if (towers.dhLevel == null)
                {
                    IDhApiLevelWrapper wrapper = findDhLevel(level);
                    if (wrapper != null)
                    {
                        attach(level, towers, wrapper);
                    }
                }
            });
        }
        fadeStart = DhFade.fadeStart();
        LEVELS.forEach(ClientTowers::updateHandoff);
        if (ticks % SAVE_INTERVAL_TICKS == 0)
        {
            for (LevelTowers towers : LEVELS.values())
            {
                towers.store.saveIfDirty(towers.saveFolder);
                towers.slabs.saveIfDirty(towers.saveFolder);
            }
        }
    }

    /** The boxes take over this much before DH's fade starts, so they're there as soon as the real blocks start fading */
    private static final double HANDOFF_MARGIN = 16.0;

    /**
     * Whether the boxes for the block area minX..maxX, minZ..maxZ should be drawn instead of the real blocks.
     * <p>
     * DH fades Minecraft's blocks out in favor of its own image (which the boxes are part of) from a distance it
     * works out itself (see {@link DhFade}). The boxes take over as soon as any part of the area comes within
     * {@link #HANDOFF_MARGIN} of that fade, so they're behind the real blocks before those start fading and nothing
     * goes missing. Minecraft (and Embeddium) also only draw a chunk once it and all eight chunks around it are
     * loaded, so where that's not the case the boxes are drawn too.
     */
    private static boolean isFar(ClientLevel level, int minX, int minZ, int maxX, int maxZ)
    {
        Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double handoff = Math.max(0, fadeStart - HANDOFF_MARGIN);
        double dx = Math.max(Math.abs(camera.x - minX), Math.abs(camera.x - (maxX + 1)));
        double dz = Math.max(Math.abs(camera.z - minZ), Math.abs(camera.z - (maxZ + 1)));
        if (dx * dx + dz * dz >= handoff * handoff)
        {
            return true;
        }
        for (int x = (minX >> 4) - 1; x <= (maxX >> 4) + 1; x++)
        {
            for (int z = (minZ >> 4) - 1; z <= (maxZ >> 4) + 1; z++)
            {
                if (!level.getChunkSource().hasChunk(x, z))
                {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isFar(ClientLevel level, TowerStore.Footprint footprint)
    {
        return isFar(level, footprint.originX(), footprint.originZ(),
                footprint.originX() + footprint.size() - 1, footprint.originZ() + footprint.size() - 1);
    }

    /** The mod must never take the game down: errors in its event handlers are logged once per handler */
    private static final Set<String> FAILED_HANDLERS = ConcurrentHashMap.newKeySet();

    private static void guard(String handler, Runnable body)
    {
        try
        {
            body.run();
        }
        catch (RuntimeException e)
        {
            if (FAILED_HANDLERS.add(handler))
            {
                FBLodCompat.LOGGER.error("Far towers and slabs: {} failed, the game continues (logged once)", handler, e);
            }
        }
    }

    private ClientTowers() { }
}
