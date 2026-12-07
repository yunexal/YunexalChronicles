package com.yunexal.chronicles.server.lifecycle;

import com.yunexal.chronicles.server.airborne.AirborneFlightSoA;
import com.yunexal.chronicles.server.airborne.OrbitalMaceCombatFSM;
import com.yunexal.chronicles.server.navigation.BaritoneServerPathfinder;
import com.yunexal.chronicles.server.network.ChronicleRedisBus;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.nms.Tier0EntityPoolManager;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.telemetry.ChronicleHttpTelemetryServer;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.logging.Logger;

/**
 * Transactional 7-Stage Graceful Shutdown Coordinator (Phase 1.6):
 * Guarantees that airborne Mace dive-bombers, mid-air swapped Elytras, active caravans,
 * and up to 20,000 dirty SoA citizen slots flush atomically to PostgreSQL 17 without
 * state corruption or splat-on-reboot bugs!
 */
public final class GracefulShutdownCoordinator {
    private final Logger logger;

    public GracefulShutdownCoordinator(Logger logger) {
        this.logger = logger;
    }

    public void executeTransactionalShutdown(
            MinecraftServer mcServer,
            AgentSoARegistry soa,
            Tier0EntityPoolManager tier0Pool,
            AirborneFlightSoA flightSoA,
            OrbitalMaceCombatFSM maceFsm,
            BaritoneServerPathfinder pathfinder,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher,
            ChronicleHttpTelemetryServer httpTelemetry,
            long serverTick,
            short currentGameDay
    ) {
        long t0 = System.currentTimeMillis();
        logger.info("[GracefulShutdown] Stage 1/7: Halting new pathfinding & evacuating human players to hub1...");

        // Stage 1: Stop async Virtual Thread A* workers
        if (pathfinder != null) {
            pathfinder.shutdown();
        }

        // Stage 2: Request Velocity evacuation for online human players
        if (mcServer != null && redisBus != null) {
            for (ServerPlayer p : mcServer.getPlayerList().getPlayers()) {
                if (!(p instanceof ChronicleBotEntity)) {
                    redisBus.requestPlayerEvacuation(p.getUUID(), "hub1");
                }
            }
        }

        // Stage 3: Restore mid-air swapped Elytras so no dive-bombing guard reboots without wings,
        // and serialize AirborneFlightSoA state into soa.airborneBlob!
        logger.info("[GracefulShutdown] Stage 3/7: Restoring mid-air swapped Elytras & snapshotting airborne kinematics...");
        if (tier0Pool != null && maceFsm != null) {
            for (Int2ObjectMap.Entry<ChronicleBotEntity> entry : tier0Pool.getActiveBotsView().int2ObjectEntrySet()) {
                int id = entry.getIntKey();
                ChronicleBotEntity bot = entry.getValue();
                maceFsm.restoreElytraIfSwapped(bot, id);
                tier0Pool.syncEntityStateBackToSoA(id, bot);
            }
        }
        if (flightSoA != null) {
            for (int id = 0; id < AgentSoARegistry.MAX_WORLD_BOTS; id++) {
                if (soa.aliveFlags[id] == AgentSoARegistry.ALIVE_ACTIVE && flightSoA.metersFlownTotal[id] > 0.0f) {
                    soa.airborneBlob[id] = flightSoA.serializeAgentAirborneState(id);
                    soa.markDirty(id);
                }
            }
        }

        // Stage 4: Dematerialize all Tier-0 NMS ServerPlayers & release Netty EmbeddedChannels
        logger.info("[GracefulShutdown] Stage 4/7: Dematerializing Tier-0 ServerPlayers & draining Netty channels...");
        if (mcServer != null && tier0Pool != null) {
            tier0Pool.dematerializeAll(mcServer);
        }

        // Stage 5: Synchronous chunked JDBC UNNEST flush of ALL remaining dirty SoA slots
        logger.info("[GracefulShutdown] Stage 5/7: Flushing all dirty SoA slots to PostgreSQL via batched UNNEST...");
        int totalFlushed = 0;
        if (dbFlusher != null) {
            totalFlushed = dbFlusher.flushDirtySynchronous(soa, serverTick, 32);
            // Stage 6: Mark node_lifecycle_fence.clean_shutdown = TRUE
            dbFlusher.markCleanShutdown(serverTick, currentGameDay);
        }

        // Stage 7: Close HTTP Telemetry, Redis Bus, and HikariCP pool
        logger.info("[GracefulShutdown] Stage 7/7: Closing HTTP telemetry, Redis Pub/Sub, and PostgreSQL pool...");
        if (httpTelemetry != null) {
            httpTelemetry.stop();
        }
        if (redisBus != null) {
            redisBus.close();
        }
        if (dbFlusher != null) {
            dbFlusher.close();
        }

        long elapsed = System.currentTimeMillis() - t0;
        logger.info("[GracefulShutdown] Clean transactional shutdown completed in " + elapsed
                + " ms (" + totalFlushed + " final dirty citizen rows persisted).");
    }
}
