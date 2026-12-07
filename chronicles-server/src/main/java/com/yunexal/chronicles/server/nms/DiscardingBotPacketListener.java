package com.yunexal.chronicles.server.nms;

import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * Custom ServerGamePacketListenerImpl subclass for Tier-0 citizens that short-circuits
 * all outbound packet serialization and disables vanilla keepalive/idle timeouts.
 */
public final class DiscardingBotPacketListener extends ServerGamePacketListenerImpl {
    private final LeakProofBotConnection botConnection;

    public DiscardingBotPacketListener(
            MinecraftServer server,
            LeakProofBotConnection connection,
            ServerPlayer player
    ) {
        super(server, connection, player, CommonListenerCookie.createInitial(player.getGameProfile(), false));
        this.botConnection = connection;
    }

    @Override
    public void send(Packet<?> packet) {
        // No-op: bots do not have remote clients; nearby human players receive tracker packets via ChunkMap
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener sendListener) {
        if (sendListener != null) {
            sendListener.onSuccess();
        }
    }

    @Override
    public void tick() {
        botConnection.tick();
    }

    @Override
    public boolean isAcceptingMessages() {
        return true;
    }
}
