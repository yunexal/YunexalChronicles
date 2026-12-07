package com.yunexal.chronicles.server.economy;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Physical World Materializer & Urban Justice Executor (Phase 6):
 *  - Strictly anti-grief Lumberjack tree validator (LeavesBlock.PERSISTENT == false && !isArtificialBlock),
 *  - Block-by-block procedural SchematicBuilder consuming actual Settlement Warehouse timber & stone,
 *  - Foot-traffic road evolution: GRASS_BLOCK -> DIRT_PATH (>= 40 steps) -> COBBLESTONE + LANTERN (>= 220 steps),
 *  - Tavern potion-brewing brawls, LOS theft checks, Goat Horn city alarms, guard arrests, prison sentences,
 *    and public executions for treason/homicide.
 */
public final class UrbanWorldMaterializerAndJustice {
    public static final short DIRT_PATH_THRESHOLD = 40;
    public static final short COBBLESTONE_ROAD_THRESHOLD = 220;

    private final UrbanEconomyAndProfessionsEngine economy;
    private final int[] prisonReleaseTick = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    private final byte[] crimeSeverityWanted = new byte[AgentSoARegistry.MAX_WORLD_BOTS]; // 0=clean, 1=theft, 3=homicide/treason

    public UrbanWorldMaterializerAndJustice(UrbanEconomyAndProfessionsEngine economy) {
        this.economy = economy;
    }

    /**
     * Anti-Grief Natural Tree Validator (Phase 6.1):
     * Returns true ONLY if:
     *  1. Target block is a natural log NEVER placed by a player or builder (!economy.isArtificialBlock), AND
     *  2. Connected crown within 4 blocks contains >= 5 natural leaves with LeavesBlock.PERSISTENT == false!
     * Guarantees Lumberjacks NEVER dismantle player houses, bridges, or town halls!
     */
    public boolean isStrictlyNaturalTreeLog(ServerLevel level, BlockPos logPos) {
        if (economy.isArtificialBlock(logPos.getX(), logPos.getY(), logPos.getZ())) {
            return false;
        }
        BlockState state = level.getBlockState(logPos);
        if (!state.is(BlockTags.LOGS)) {
            return false;
        }
        int naturalLeavesFound = 0;
        for (int dy = 0; dy <= 7; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos check = logPos.offset(dx, dy, dz);
                    BlockState leaf = level.getBlockState(check);
                    if (leaf.is(BlockTags.LEAVES)
                            && leaf.hasProperty(LeavesBlock.PERSISTENT)
                            && !leaf.getValue(LeavesBlock.PERSISTENT)) {
                        naturalLeavesFound++;
                        if (naturalLeavesFound >= 5) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Records citizen/caravan footsteps and organically upgrades terrain into paths & cobblestone roads with lanterns!
     */
    public void onCitizenFootstep(ServerLevel level, BlockPos groundPos, int weight) {
        short heat = economy.recordFootstep(groundPos.getX(), groundPos.getZ(), weight);
        BlockState ground = level.getBlockState(groundPos);

        if (heat >= COBBLESTONE_ROAD_THRESHOLD && (ground.is(Blocks.DIRT_PATH) || ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT))) {
            level.setBlock(groundPos, Blocks.COBBLESTONE.defaultBlockState(), 3);
            economy.markArtificialBlock(groundPos.getX(), groundPos.getY(), groundPos.getZ());
            // Place street lantern post every 12 blocks along major cobblestone arteries
            if (Math.floorMod(groundPos.getX(), 12) == 0 && Math.floorMod(groundPos.getZ(), 12) == 0) {
                BlockPos post = groundPos.offset(2, 1, 0);
                if (level.getBlockState(post).isAir() && level.getBlockState(post.above()).isAir()) {
                    level.setBlock(post, Blocks.OAK_FENCE.defaultBlockState(), 3);
                    level.setBlock(post.above(), Blocks.LANTERN.defaultBlockState(), 3);
                    economy.markArtificialBlock(post.getX(), post.getY(), post.getZ());
                    economy.markArtificialBlock(post.getX(), post.getY() + 1, post.getZ());
                }
            }
        } else if (heat >= DIRT_PATH_THRESHOLD && (ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT))) {
            if (level.getBlockState(groundPos.above()).isAir()) {
                level.setBlock(groundPos, Blocks.DIRT_PATH.defaultBlockState(), 3);
            }
        }
    }

    /**
     * Block-by-block Schematic Construction consuming real SettlementWarehouse timber & stone (Phase 6.3).
     * Never spawns free blocks out of thin air!
     */
    public boolean placeNextSchematicBlock(
            ServerLevel level,
            ChronicleBotEntity builderBot,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            BlockPos origin,
            int stepIndex
    ) {
        if (ledger == null) return false;
        // Deterministic 7x5x7 medieval cottage / watchtower shell indexed by stepIndex (0..195)
        int w = 7, d = 7, h = 4;
        int layerArea = w * d;
        int y = stepIndex / layerArea;
        if (y >= h) return false;
        int rem = stepIndex % layerArea;
        int dx = rem % w;
        int dz = rem / w;

        boolean isBorder = (dx == 0 || dx == w - 1 || dz == 0 || dz == d - 1);
        boolean isCorner = (dx == 0 || dx == w - 1) && (dz == 0 || dz == d - 1);
        boolean isDoorway = (dz == 0 && dx == w / 2 && (y == 0 || y == 1));
        if (!isBorder && y < h - 1) {
            return true; // Interior air space
        }
        if (isDoorway) {
            return true;
        }

        BlockPos targetPos = origin.offset(dx, y, dz);
        if (!level.getBlockState(targetPos).isAir() && !level.getBlockState(targetPos).canBeReplaced()) {
            return true;
        }

        BlockState toPlace;
        if (y == 0 || isCorner) {
            if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] > 0) {
                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE]--;
                toPlace = Blocks.COBBLESTONE.defaultBlockState();
            } else if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] > 0) {
                // Early wood-age camp uses timber foundations before stone is mined!
                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
                toPlace = Blocks.OAK_LOG.defaultBlockState();
            } else {
                return false;
            }
        } else {
            if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] <= 0) return false;
            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
            toPlace = (y == h - 1) ? Blocks.SPRUCE_SLAB.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState();
        }

        level.setBlock(targetPos, toPlace, 3);
        economy.markArtificialBlock(targetPos.getX(), targetPos.getY(), targetPos.getZ());
        ledger.builtBlocks++;
        if (ledger.builtBlocks % 16 == 0 && ledger.bedCapacity < 120) {
            ledger.bedCapacity += 2;
        }
        if (builderBot != null) {
            builderBot.swing(InteractionHand.MAIN_HAND, true);
        }
        return true;
    }

    /**
     * Tavern Nightlife & Fistfight Brawls (Phase 6.5):
     * Drunk rivals (affinity < -30) brew/quaff tavern ale (Strength I + Nausea) and engage in non-lethal fistfights!
     */
    public void triggerTavernDrinkAndCheckBrawl(
            ChronicleBotEntity patronA,
            int agentA,
            ChronicleBotEntity patronB,
            int agentB,
            BoundedSocialAndPersonalitySoA social
    ) {
        patronA.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 400, 0));
        patronA.addEffect(new MobEffectInstance(MobEffects.CONFUSION, 200, 0));
        if (patronB != null && social.getDirectAffinity(agentA, agentB, 0) < -30
                && ThreadLocalRandom.current().nextFloat() < 0.35f) {
            // Non-lethal fistfight (unarmed swing)
            patronA.getInventory().selected = 8; // Empty fist slot
            if (patronA.getHealth() > 6.0f && patronB.getHealth() > 6.0f) {
                patronA.attack(patronB);
                patronA.swing(InteractionHand.MAIN_HAND, true);
            }
        }
    }

    /**
     * Crime, Line-of-Sight Witness Check, Goat Horn Alarm, Prison Arrest & Public Execution (Phase 6.6).
     */
    public void reportTheftOrCrimeWithLosCheck(
            ServerLevel level,
            ChronicleBotEntity culprit,
            int culpritId,
            ChronicleBotEntity guardWitness,
            byte severity,
            int kingdomId,
            short currentGameDay,
            PostgresBatchFlusher dbFlusher
    ) {
        if (guardWitness != null) {
            HitResult los = level.clip(new ClipContext(
                    guardWitness.getEyePosition(),
                    culprit.getEyePosition(),
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    guardWitness
            ));
            if (los.getType() != HitResult.Type.MISS) {
                return; // Occluded behind walls -> crime goes unwitnessed!
            }
            // Sound vanilla Goat Horn ("Call" / variant 5) audible across the town!
            var hornHolder = SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(
                    Math.min(5, SoundEvents.GOAT_HORN_SOUND_VARIANTS.size() - 1));
            level.playSound(null, guardWitness.blockPosition(), hornHolder.value(), SoundSource.RECORDS, 16.0f, 1.0f);
            guardWitness.swing(InteractionHand.OFF_HAND, true);
        }

        crimeSeverityWanted[culpritId] = (byte) Math.max(crimeSeverityWanted[culpritId], severity);
        if (severity >= 3 && dbFlusher != null) {
            dbFlusher.recordChronicleAsync(
                    kingdomId,
                    currentGameDay,
                    3,
                    "Сурена тривога! Варта оголосила полювання на злочинця " + culprit.getGameProfile().getName() + " за державну зраду чи вбивство!",
                    culprit.getBlockX(),
                    culprit.getBlockZ()
            );
        }
    }

    public boolean isWantedCriminal(int agentId) {
        return crimeSeverityWanted[agentId] > 0;
    }

    public byte getCrimeSeverity(int agentId) {
        return crimeSeverityWanted[agentId];
    }

    public void arrestIntoPrison(int agentId, long currentTick, int durationTicks) {
        crimeSeverityWanted[agentId] = 0;
        prisonReleaseTick[agentId] = (int) (currentTick + durationTicks);
    }

    public boolean isImprisoned(int agentId, long currentTick) {
        int rel = prisonReleaseTick[agentId];
        if (rel <= 0) return false;
        if (currentTick >= rel) {
            prisonReleaseTick[agentId] = 0;
            return false;
        }
        return true;
    }

    /**
     * Executes public execution on town scaffold for capital crimes (severity >= 3: homicide / high treason).
     */
    public void executeCapitalSentence(
            ChronicleBotEntity executioner,
            ChronicleBotEntity condemned,
            int condemnedId,
            int kingdomId,
            short currentGameDay,
            PostgresBatchFlusher dbFlusher
    ) {
        crimeSeverityWanted[condemnedId] = 0;
        if (executioner != null) {
            executioner.getInventory().setItem(0, new net.minecraft.world.item.ItemStack(Items.IRON_AXE));
            executioner.getInventory().selected = 0;
            executioner.swing(InteractionHand.MAIN_HAND, true);
        }
        condemned.hurtServer(condemned.serverLevel(), condemned.damageSources().genericKill(), 1000.0f);
        if (dbFlusher != null) {
            dbFlusher.recordChronicleAsync(
                    kingdomId,
                    currentGameDay,
                    4,
                    "На міському ешафоті виконано публічну страту злочинця " + condemned.getGameProfile().getName() + "!",
                    condemned.getBlockX(),
                    condemned.getBlockZ()
            );
        }
    }
}
