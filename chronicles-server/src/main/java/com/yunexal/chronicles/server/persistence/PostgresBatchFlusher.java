package com.yunexal.chronicles.server.persistence;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * High-throughput PostgreSQL 17 persistence engine using JDBC UNNEST array batching
 * on Java 21 Virtual Threads so 20,000-bot dirty flushes never stall the main server tick.
 */
public final class PostgresBatchFlusher {
    public static final int BATCH_CHUNK_SIZE = 1_500;

    private static final String UNNEST_UPSERT_SQL = """
            INSERT INTO citizen_agents (
                agent_id, agent_uuid, alive_flag, lod_tier, first_name_id, dynasty_name_id,
                skin_variant_id, dimension_id, pos_x, pos_y, pos_z, vel_x, vel_y, vel_z,
                yaw, pitch, health, max_health, hunger, kingdom_id, settlement_id,
                profession_id, birth_game_day, updated_tick
            )
            SELECT * FROM UNNEST(
                ?::int4[], ?::uuid[], ?::int2[], ?::int2[], ?::int4[], ?::int4[],
                ?::int2[], ?::int2[], ?::float8[], ?::float8[], ?::float8[], ?::float4[], ?::float4[], ?::float4[],
                ?::float4[], ?::float4[], ?::float4[], ?::float4[], ?::float4[], ?::int4[], ?::int4[],
                ?::int2[], ?::int2[], ?::int8[]
            )
            ON CONFLICT (agent_id) DO UPDATE SET
                alive_flag = EXCLUDED.alive_flag,
                lod_tier = EXCLUDED.lod_tier,
                dimension_id = EXCLUDED.dimension_id,
                pos_x = EXCLUDED.pos_x,
                pos_y = EXCLUDED.pos_y,
                pos_z = EXCLUDED.pos_z,
                vel_x = EXCLUDED.vel_x,
                vel_y = EXCLUDED.vel_y,
                vel_z = EXCLUDED.vel_z,
                yaw = EXCLUDED.yaw,
                pitch = EXCLUDED.pitch,
                health = EXCLUDED.health,
                max_health = EXCLUDED.max_health,
                hunger = EXCLUDED.hunger,
                kingdom_id = EXCLUDED.kingdom_id,
                settlement_id = EXCLUDED.settlement_id,
                profession_id = EXCLUDED.profession_id,
                updated_tick = EXCLUDED.updated_tick
            """;

    private final Logger logger;
    private final String nodeId;
    private final HikariDataSource dataSource;
    private final ExecutorService virtualIoPool = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean flushInFlight = new AtomicBoolean(false);
    private final AtomicLong lastFlushMicros = new AtomicLong(0L);
    private final AtomicLong totalRowsFlushed = new AtomicLong(0L);

    public PostgresBatchFlusher(Logger logger, String nodeId, String jdbcUrl, String user, String password) {
        this.logger = logger;
        this.nodeId = nodeId;
        HikariConfig cfg = new HikariConfig();
        cfg.setDriverClassName(org.postgresql.Driver.class.getName());
        cfg.setJdbcUrl(jdbcUrl);
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(8);
        cfg.setMinimumIdle(2);
        cfg.setConnectionTimeout(2_500L);
        cfg.setPoolName("Chronicles-PG-Pool");
        this.dataSource = new HikariDataSource(cfg);
    }

    public HikariDataSource getDataSource() {
        return dataSource;
    }

    public void initializeSchema() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("schema.sql")) {
            if (in == null) {
                throw new IllegalStateException("Missing embedded schema.sql resource");
            }
            String ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute(ddl);
            }
        }
    }

    /**
     * Checks whether previous boot ended cleanly and marks current boot as active (clean_shutdown = FALSE).
     */
    public boolean checkAndMarkBootStart(long worldSeed) {
        boolean previousWasClean = true;
        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement sel = conn.prepareStatement("SELECT clean_shutdown FROM world_meta WHERE node_id = ?")) {
                sel.setString(1, nodeId);
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        previousWasClean = rs.getBoolean(1);
                    }
                }
            }
            try (PreparedStatement up = conn.prepareStatement("""
                    INSERT INTO world_meta (node_id, world_seed, total_ticks, current_game_day, clean_shutdown, updated_at)
                    VALUES (?, ?, 0, 1, FALSE, NOW())
                    ON CONFLICT (node_id) DO UPDATE SET clean_shutdown = FALSE, updated_at = NOW()
                    """)) {
                up.setString(1, nodeId);
                up.setLong(2, worldSeed);
                up.executeUpdate();
            }
        } catch (Exception ex) {
            logger.warning("Failed world_meta boot check: " + ex.getMessage());
        }
        return previousWasClean;
    }

    public int loadLivingAgentsOnBoot(AgentSoARegistry soa, boolean sanitizeDirtyCrashAirborne) {
        int loaded = 0;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM citizen_agents WHERE alive_flag = 1");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                int id = rs.getInt("agent_id");
                UUID uuid = (UUID) rs.getObject("agent_uuid");
                if (!soa.hydrateSpecificSlot(id, uuid)) continue;
                soa.lodTier[id] = AgentSoARegistry.LOD_TIER_2_MACRO;
                soa.firstNameId[id] = rs.getInt("first_name_id");
                soa.dynastyNameId[id] = rs.getInt("dynasty_name_id");
                soa.skinVariantId[id] = rs.getShort("skin_variant_id");
                soa.dimensionId[id] = rs.getByte("dimension_id");
                soa.posX[id] = rs.getDouble("pos_x");
                soa.posY[id] = rs.getDouble("pos_y");
                soa.posZ[id] = rs.getDouble("pos_z");
                soa.velX[id] = sanitizeDirtyCrashAirborne ? 0f : rs.getFloat("vel_x");
                soa.velY[id] = sanitizeDirtyCrashAirborne ? 0f : rs.getFloat("vel_y");
                soa.velZ[id] = sanitizeDirtyCrashAirborne ? 0f : rs.getFloat("vel_z");
                soa.yaw[id] = rs.getFloat("yaw");
                soa.pitch[id] = rs.getFloat("pitch");
                soa.health[id] = rs.getFloat("health");
                soa.maxHealth[id] = rs.getFloat("max_health");
                soa.hunger[id] = rs.getFloat("hunger");
                soa.kingdomId[id] = rs.getInt("kingdom_id");
                soa.settlementId[id] = rs.getInt("settlement_id");
                soa.professionId[id] = rs.getByte("profession_id");
                soa.birthGameDay[id] = rs.getShort("birth_game_day");
                soa.airborneBlob[id] = rs.getBytes("airborne_state_blob");
                soa.inventoryNbt[id] = rs.getBytes("inventory_nbt");
                loaded++;
            }
            soa.rebuildFreeListAfterBootHydration();
            // Clear dirty bits just set by boot hydration
            int[] dummy = new int[AgentSoARegistry.MAX_WORLD_BOTS];
            soa.drainDirtyBatch(dummy, dummy.length);
        } catch (Exception ex) {
            logger.warning("Failed hydrating living agents from PostgreSQL: " + ex.getMessage());
        }
        return loaded;
    }

    public void triggerAsyncDirtyFlush(AgentSoARegistry soa, long currentTick, int maxBatches) {
        if (!flushInFlight.compareAndSet(false, true)) {
            return;
        }
        virtualIoPool.submit(() -> {
            try {
                flushDirtySynchronous(soa, currentTick, maxBatches);
            } finally {
                flushInFlight.set(false);
            }
        });
    }

    public int flushDirtySynchronous(AgentSoARegistry soa, long currentTick, int maxBatches) {
        int[] batchIds = new int[BATCH_CHUNK_SIZE];
        int totalWritten = 0;
        long t0 = System.nanoTime();

        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(UNNEST_UPSERT_SQL)) {
            for (int b = 0; b < maxBatches; b++) {
                int count = soa.drainDirtyBatch(batchIds, BATCH_CHUNK_SIZE);
                if (count == 0) break;

                Integer[] agentIds = new Integer[count];
                UUID[] uuids = new UUID[count];
                Short[] alive = new Short[count];
                Short[] lod = new Short[count];
                Integer[] fn = new Integer[count];
                Integer[] dn = new Integer[count];
                Short[] skin = new Short[count];
                Short[] dim = new Short[count];
                Double[] px = new Double[count];
                Double[] py = new Double[count];
                Double[] pz = new Double[count];
                Float[] vx = new Float[count];
                Float[] vy = new Float[count];
                Float[] vz = new Float[count];
                Float[] yaws = new Float[count];
                Float[] pitches = new Float[count];
                Float[] hp = new Float[count];
                Float[] maxHp = new Float[count];
                Float[] food = new Float[count];
                Integer[] kId = new Integer[count];
                Integer[] sId = new Integer[count];
                Short[] prof = new Short[count];
                Short[] bDay = new Short[count];
                Long[] ticks = new Long[count];

                for (int i = 0; i < count; i++) {
                    int id = batchIds[i];
                    agentIds[i] = id;
                    uuids[i] = soa.getUuid(id);
                    alive[i] = (short) soa.aliveFlags[id];
                    lod[i] = (short) soa.lodTier[id];
                    fn[i] = soa.firstNameId[id];
                    dn[i] = soa.dynastyNameId[id];
                    skin[i] = soa.skinVariantId[id];
                    dim[i] = (short) soa.dimensionId[id];
                    px[i] = soa.posX[id];
                    py[i] = soa.posY[id];
                    pz[i] = soa.posZ[id];
                    vx[i] = soa.velX[id];
                    vy[i] = soa.velY[id];
                    vz[i] = soa.velZ[id];
                    yaws[i] = soa.yaw[id];
                    pitches[i] = soa.pitch[id];
                    hp[i] = soa.health[id];
                    maxHp[i] = soa.maxHealth[id];
                    food[i] = soa.hunger[id];
                    kId[i] = soa.kingdomId[id];
                    sId[i] = soa.settlementId[id];
                    prof[i] = (short) soa.professionId[id];
                    bDay[i] = soa.birthGameDay[id];
                    ticks[i] = currentTick;
                }

                Array a0 = conn.createArrayOf("int4", agentIds);
                Array a1 = conn.createArrayOf("uuid", uuids);
                Array a2 = conn.createArrayOf("int2", alive);
                Array a3 = conn.createArrayOf("int2", lod);
                Array a4 = conn.createArrayOf("int4", fn);
                Array a5 = conn.createArrayOf("int4", dn);
                Array a6 = conn.createArrayOf("int2", skin);
                Array a7 = conn.createArrayOf("int2", dim);
                Array a8 = conn.createArrayOf("float8", px);
                Array a9 = conn.createArrayOf("float8", py);
                Array a10 = conn.createArrayOf("float8", pz);
                Array a11 = conn.createArrayOf("float4", vx);
                Array a12 = conn.createArrayOf("float4", vy);
                Array a13 = conn.createArrayOf("float4", vz);
                Array a14 = conn.createArrayOf("float4", yaws);
                Array a15 = conn.createArrayOf("float4", pitches);
                Array a16 = conn.createArrayOf("float4", hp);
                Array a17 = conn.createArrayOf("float4", maxHp);
                Array a18 = conn.createArrayOf("float4", food);
                Array a19 = conn.createArrayOf("int4", kId);
                Array a20 = conn.createArrayOf("int4", sId);
                Array a21 = conn.createArrayOf("int2", prof);
                Array a22 = conn.createArrayOf("int2", bDay);
                Array a23 = conn.createArrayOf("int8", ticks);

                ps.setArray(1, a0);
                ps.setArray(2, a1);
                ps.setArray(3, a2);
                ps.setArray(4, a3);
                ps.setArray(5, a4);
                ps.setArray(6, a5);
                ps.setArray(7, a6);
                ps.setArray(8, a7);
                ps.setArray(9, a8);
                ps.setArray(10, a9);
                ps.setArray(11, a10);
                ps.setArray(12, a11);
                ps.setArray(13, a12);
                ps.setArray(14, a13);
                ps.setArray(15, a14);
                ps.setArray(16, a15);
                ps.setArray(17, a16);
                ps.setArray(18, a17);
                ps.setArray(19, a18);
                ps.setArray(20, a19);
                ps.setArray(21, a20);
                ps.setArray(22, a21);
                ps.setArray(23, a22);
                ps.setArray(24, a23);

                ps.executeUpdate();
                totalWritten += count;
            }
        } catch (Exception ex) {
            logger.warning("PostgreSQL UNNEST batch flush error (re-marking dirty): " + ex.getMessage());
            for (int id : batchIds) {
                if (id >= 0 && soa.aliveFlags[id] == AgentSoARegistry.ALIVE_ACTIVE) {
                    soa.markDirty(id);
                }
            }
        }

        if (totalWritten > 0) {
            lastFlushMicros.set((System.nanoTime() - t0) / 1_000L);
            totalRowsFlushed.addAndGet(totalWritten);
        }
        return totalWritten;
    }

    public void recordChronicleAsync(int kingdomId, short gameDay, int severity, String textUk, int x, int z) {
        virtualIoPool.submit(() -> {
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement("""
                         INSERT INTO kingdom_chronicle_entries (kingdom_id, game_day, severity, entry_text_uk, world_x, world_z)
                         VALUES (?, ?, ?, ?, ?, ?)
                         """)) {
                ps.setInt(1, kingdomId);
                ps.setShort(2, gameDay);
                ps.setShort(3, (short) severity);
                ps.setString(4, textUk);
                ps.setInt(5, x);
                ps.setInt(6, z);
                ps.executeUpdate();
            } catch (Exception ignored) {
            }
        });
    }

    public void markCleanShutdown(long totalTicks, int currentGameDay) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     UPDATE world_meta
                     SET total_ticks = ?, current_game_day = ?, clean_shutdown = TRUE, updated_at = NOW()
                     WHERE node_id = ?
                     """)) {
            ps.setLong(1, totalTicks);
            ps.setInt(2, currentGameDay);
            ps.setString(3, nodeId);
            ps.executeUpdate();
        } catch (Exception ex) {
            logger.warning("Failed marking clean_shutdown=TRUE: " + ex.getMessage());
        }
    }

    public long getLastFlushMicros() {
        return lastFlushMicros.get();
    }

    public long getTotalRowsFlushed() {
        return totalRowsFlushed.get();
    }

    public void close() {
        virtualIoPool.shutdown();
        dataSource.close();
    }
}
