package com.yunexal.chronicles.server.nms;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * Leak-proof NMS Connection backed by a Netty EmbeddedChannel whose outbound pipeline
 * immediately releases ReferenceCounted ByteBufs and drainsEmbeddedChannel queues.
 * Prevents Netty DirectByteBuf OOMs across 80 materialized Tier-0 ServerPlayers.
 */
public final class LeakProofBotConnection extends Connection {
    private static final SocketAddress BOT_LOCAL_ADDRESS = new InetSocketAddress("127.0.0.1", 0);
    private final EmbeddedChannel embeddedChannel;

    public LeakProofBotConnection() {
        super(PacketFlow.SERVERBOUND);
        this.embeddedChannel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                ReferenceCountUtil.safeRelease(msg);
                promise.setSuccess();
            }
        });
        this.embeddedChannel.config().setAutoRead(false);
        this.channel = this.embeddedChannel;
        this.address = BOT_LOCAL_ADDRESS;
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public boolean isMemoryConnection() {
        return true;
    }

    @Override
    public void send(Packet<?> packet) {
        // Immediately discard outbound packets destined for the simulated bot itself
        ReferenceCountUtil.safeRelease(packet);
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener) {
        ReferenceCountUtil.safeRelease(packet);
        if (listener != null) {
            listener.onSuccess();
        }
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {
        ReferenceCountUtil.safeRelease(packet);
        if (listener != null) {
            listener.onSuccess();
        }
    }

    @Override
    public void tick() {
        // Drain any accidentally enqueued Netty buffers so DirectMemory stays at 0 bytes
        if (!embeddedChannel.outboundMessages().isEmpty()) {
            Object msg;
            while ((msg = embeddedChannel.outboundMessages().poll()) != null) {
                ReferenceCountUtil.safeRelease(msg);
            }
        }
        if (!embeddedChannel.inboundMessages().isEmpty()) {
            Object msg;
            while ((msg = embeddedChannel.inboundMessages().poll()) != null) {
                ReferenceCountUtil.safeRelease(msg);
            }
        }
    }

    public void closeCleanly() {
        tick();
        embeddedChannel.finishAndReleaseAll();
    }
}
