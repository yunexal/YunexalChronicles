package com.yunexal.chronicles.server.network;

import com.yunexal.chronicles.protocol.ChronicleChannels;
import com.yunexal.chronicles.protocol.ChronicleWireCodec;
import com.yunexal.chronicles.protocol.NodeHeartbeatPayload;
import com.yunexal.chronicles.protocol.WorldMilestoneEvent;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;

import java.time.Duration;
import java.util.UUID;
import java.util.logging.Logger;

public final class ChronicleRedisBus {
    private final Logger logger;
    private RedisClient client;
    private StatefulRedisConnection<String, String> connection;

    public ChronicleRedisBus(Logger logger) {
        this.logger = logger;
    }

    public void connect(String host, int port, String password) {
        try {
            RedisURI.Builder b = RedisURI.builder()
                    .withHost(host)
                    .withPort(port)
                    .withTimeout(Duration.ofSeconds(3));
            if (password != null && !password.isBlank()) {
                b.withPassword(password.toCharArray());
            }
            this.client = RedisClient.create(b.build());
            this.connection = client.connect();
            logger.info("Connected to Chronicles Redis Pub/Sub bus at " + host + ":" + port);
        } catch (Exception ex) {
            logger.warning("Chronicles Redis connection warning: " + ex.getMessage());
        }
    }

    public void publishHeartbeat(NodeHeartbeatPayload hb) {
        if (connection == null || !connection.isOpen()) return;
        String json = ChronicleWireCodec.toJson(hb);
        connection.async().setex(ChronicleChannels.HEARTBEAT_STATE_KEY_PREFIX + hb.nodeId(), 5L, json);
        connection.async().publish(ChronicleChannels.HEARTBEAT, json);
    }

    public void publishMilestone(WorldMilestoneEvent milestone) {
        if (connection == null || !connection.isOpen()) return;
        connection.async().publish(ChronicleChannels.MILESTONE, ChronicleWireCodec.toJson(milestone));
    }

    public void requestPlayerEvacuation(UUID playerUuid, String hubId) {
        if (connection == null || !connection.isOpen()) return;
        connection.async().publish(ChronicleChannels.ROUTE_REQ, playerUuid + ":" + hubId);
    }

    public void close() {
        try {
            if (connection != null) connection.close();
            if (client != null) client.shutdown();
        } catch (Exception ignored) {
        }
    }
}
