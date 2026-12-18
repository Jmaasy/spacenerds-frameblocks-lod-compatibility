package dev.jeffreymaas.fblodcompat;

import net.minecraft.client.Minecraft;
import net.minecraft.util.thread.BlockableEventLoop;

/** Kept apart so client classes are only loaded when a client level is processed */
final class ClientAccess
{
    static BlockableEventLoop<?> gameThread()
    {
        return Minecraft.getInstance();
    }

    private ClientAccess() { }
}
