package com.yunexal.chronicles.server.navigation;

import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.survival.BoryaBreakingAndEscape;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Ported directly from Borya (mcfriend) WalkerEntity.java movement execution controller:
 *  - Fluid drive(move) with Borya's exact ASCEND jump timing (lift > 0.3 && distSq < 1.96),
 *  - approach() & glide() deceleration before sharp >= 60 deg turns, slippery ice, and final goal,
 *  - Look-Ahead Gaze (targets step + 2 at eye height, min 3.0m) for human head motion,
 *  - Edge-aligned parabolic leap(move) for 2-3 block JUMP / DROP parkour gaps,
 *  - Controlled DESCEND drop braking (спускСадится) so bots land cleanly inside the target cell,
 *  - SWIM buoyancy + STEP_OUT shore exit, DOOR/FenceGate opening, BRIDGE/PILLAR/DIG execution,
 *  - Water Bucket MLG reflex,
 *  - Borya's blame(move) banned-edge memory when stuck > 35 ticks (forces instant route bypass!).
 *
 * Strictly zero setPos() calls — 100% simulated player inputs passed into native ServerPlayer travel(Vec3)!
 */
public final class BoryaMovementMotor {
    public static final int MAX_STUCK_TICKS = 36;

    public static final class MotorState {
        public BoryaRoute route = BoryaRoute.NONE;
        public int step = 0;
        public int stuckTicks = 0;
        public int miningTicks = 0;
        public boolean leaping = false;
        public boolean leftGround = false;
        public int airTicks = 0;
        public double leapUx = 0.0;
        public double leapUz = 0.0;
        public final Set<BoryaMove.Leap> bannedEdges = new HashSet<>(8);

        public void acceptNewRoute(BoryaRoute newRoute) {
            this.route = (newRoute != null) ? newRoute : BoryaRoute.NONE;
            this.step = 0;
            this.stuckTicks = 0;
            this.miningTicks = 0;
            this.leaping = false;
            this.leftGround = false;
            this.airTicks = 0;
        }

        public void clearRoute() {
            acceptNewRoute(BoryaRoute.NONE);
        }
    }

    public enum TickStatus {
        MOVING,
        ARRIVED,
        STUCK_NEED_REPATH
    }

    public TickStatus tick(ChronicleBotEntity bot, MotorState st) {
        return tick(bot, st, null);
    }

    public TickStatus tick(ChronicleBotEntity bot, MotorState st, Predicate<BlockPos> isArtificial) {
        // 1. Emergency Water Bucket MLG reflex when falling > 5 blocks toward solid ground
        if (tickWaterBucketMlgReflex(bot)) {
            return TickStatus.MOVING;
        }

        if (st.route == null || st.route.isEmpty() || st.step >= st.route.size()) {
            bot.clearInputs();
            return TickStatus.ARRIVED;
        }

        ServerLevel level = bot.serverLevel();

        // Advance smoothly across already-reached intermediate waypoints (Borya's reached() check)
        while (!st.leaping && st.step < st.route.size()) {
            BoryaMove cur = st.route.move(st.step);
            if (hasReached(bot, level, cur)) {
                st.step++;
                st.stuckTicks = 0;
                st.miningTicks = 0;
            } else {
                break;
            }
        }

        if (st.step >= st.route.size()) {
            bot.clearInputs();
            return TickStatus.ARRIVED;
        }

        BoryaMove move = st.route.move(st.step);

        // 2. Parabolic JUMP / DROP execution (ported from Borya WalkerEntity.leap())
        if (st.leaping || move.kind() == BoryaMove.Kind.JUMP || move.kind() == BoryaMove.Kind.DROP) {
            return executeLeap(bot, level, st, move);
        }

        // 3. DIG / Block clearing top-to-bottom (handles falling sand/gravel cleanly without grieving structures!)
        if (!move.breaks().isEmpty()) {
            for (int idx = move.breaks().size() - 1; idx >= 0; idx--) {
                BlockPos breakPos = move.breaks().get(idx);
                BlockState bs = level.getBlockState(breakPos);
                if (!bs.isAir() && !BoryaTerrain.passable(level, breakPos, bs)) {
                    if (isArtificial != null && isArtificial.test(breakPos)) {
                        st.bannedEdges.add(move.asLeap());
                        return TickStatus.STUCK_NEED_REPATH;
                    }
                    if (!bs.getFluidState().isEmpty() || bs.getDestroySpeed(level, breakPos) < 0.0f) {
                        st.bannedEdges.add(move.asLeap());
                        return TickStatus.STUCK_NEED_REPATH;
                    }
                    selectOptimalToolFor(bot, bs);
                    aimHeadAt(bot, breakPos.getX() + 0.5, breakPos.getY() + 0.5, breakPos.getZ() + 0.5);
                    bot.clearInputs();
                    bot.swing(InteractionHand.MAIN_HAND, true);
                    int requiredTicks = Math.min(55, BoryaBreakingAndEscape.computeVanillaBreakTicks(
                            level, breakPos, bs, bot.getMainHandItem(), bot.onGround()));
                    st.miningTicks++;
                    int stage = Math.min(9, (st.miningTicks * 9) / Math.max(1, requiredTicks));
                    level.destroyBlockProgress(bot.getId(), breakPos, stage);
                    if (st.miningTicks >= requiredTicks) {
                        level.destroyBlock(breakPos, true, bot);
                        level.destroyBlockProgress(bot.getId(), breakPos, -1);
                        BoryaBreakingAndEscape.collectNearbyDrops(bot, level, breakPos, 2.5);
                        st.miningTicks = 0;
                        st.stuckTicks = 0;
                    }
                    return TickStatus.MOVING;
                }
            }
        }

        // 4. DOOR & FenceGate automatic opening (ported from Borya)
        BlockState targetFeet = level.getBlockState(move.to());
        if (BoryaTerrain.shutDoor(targetFeet)) {
            level.setBlock(move.to(), targetFeet.setValue(DoorBlock.OPEN, true), 3);
            bot.swing(InteractionHand.MAIN_HAND, true);
        } else if (BoryaTerrain.shutGate(level, move.to())) {
            level.setBlock(move.to(), targetFeet.setValue(FenceGateBlock.OPEN, true), 3);
            bot.swing(InteractionHand.MAIN_HAND, true);
        }

        // 5. BRIDGE / STEP_OUT block placement BEFORE stepping across (never holds Shift!)
        if (move.kind() == BoryaMove.Kind.BRIDGE || move.kind() == BoryaMove.Kind.STEP_OUT) {
            BlockPos placeAt = move.placedBlock();
            if (placeAt != null && level.getBlockState(placeAt).canBeReplaced()) {
                ItemStack used = takeDisposableBlock(bot, false);
                if (!used.isEmpty()) {
                    level.setBlock(placeAt, blockForItem(used).defaultBlockState(), 3);
                    bot.swing(InteractionHand.MAIN_HAND, true);
                }
            }
        }

        // 6. PILLAR execution (exact Borya WalkerEntity.java:2433 rule)
        if (move.kind() == BoryaMove.Kind.PILLAR) {
            BlockPos placeAt = move.placedBlock();
            aimHeadAt(bot, placeAt.getX() + 0.5, placeAt.getY() + 0.2, placeAt.getZ() + 0.5);
            if (bot.getY() >= move.from().getY() + 0.95 && level.getBlockState(placeAt).canBeReplaced()) {
                ItemStack used = takeDisposableBlock(bot, true);
                if (!used.isEmpty()) {
                    level.setBlock(placeAt, blockForItem(used).defaultBlockState(), 3);
                    bot.swing(InteractionHand.MAIN_HAND, true);
                }
            }
            bot.applySimulatedInputs(0.0f, 0.0f, bot.onGround(), false, false);
            return checkStuck(st, move);
        }

        // 7. Standard Borya drive(move): WALK, DIAGONAL, ASCEND, DESCEND, SWIM, LADDER, DOOR, STEP_OUT
        return executeDrive(bot, level, st, move);
    }

    /**
     * Ported directly from Borya WalkerEntity.drive(Move):
     * Computes look-ahead gaze, approach() & glide() deceleration, swim buoyancy,
     * controlled DESCEND drop braking, and Borya's exact ASCEND jump distance (< 1.96).
     */
    private TickStatus executeDrive(ChronicleBotEntity bot, ServerLevel level, MotorState st, BoryaMove move) {
        double cx = move.to().getX() + 0.5;
        double cz = move.to().getZ() + 0.5;
        double dx = cx - bot.getX();
        double dz = cz - bot.getZ();
        double horizDistSq = dx * dx + dz * dz;
        double horizDist = Math.sqrt(horizDistSq);

        // Controlled DESCEND drop braking (Borya спускСадится): prevents overshooting off ledges!
        if (move.kind() == BoryaMove.Kind.DESCEND && !bot.onGround() && !bot.isInWater()
                && bot.getDeltaMovement().y < -0.05 && shouldBrakeOnDescend(st)) {
            double targetY = BoryaTerrain.footHeight(level, move.to());
            double heightLeft = bot.getY() - targetY;
            if (heightLeft > 0.25 && heightLeft < 3.5) {
                float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
                bot.setYRot(yaw);
                bot.setYHeadRot(yaw);
                float gentleForward = (horizDist > 0.35) ? 0.45f : 0.0f;
                bot.applySimulatedInputs(gentleForward, 0.0f, false, false, false);
                return checkStuck(st, move);
            }
        }

        // Borya's smooth Look-Ahead Gaze (targets step + 2 at eye height, >= 3.0m ahead!)
        int gazeStep = Math.min(st.step + 2, st.route.size() - 1);
        BlockPos aheadPos = st.route.target(gazeStep);
        double gazeX = aheadPos.getX() + 0.5;
        double gazeY = aheadPos.getY() + bot.getEyeHeight();
        double gazeZ = aheadPos.getZ() + 0.5;
        double gdx = gazeX - bot.getX();
        double gdz = gazeZ - bot.getZ();
        double gDist = Math.sqrt(gdx * gdx + gdz * gdz);
        if (gDist < 3.0 && horizDist > 0.05) {
            gazeX = bot.getX() + (dx / horizDist) * 3.5;
            gazeZ = bot.getZ() + (dz / horizDist) * 3.5;
        }
        // Steering body yaw strictly points along current move (dx, dz); head gently leads toward gaze!
        float moveYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
        float headYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-(gazeX - bot.getX()), gazeZ - bot.getZ())));
        float smoothBodyYaw = Mth.wrapDegrees(bot.getYRot() + Mth.clamp(Mth.wrapDegrees(moveYaw - bot.getYRot()), -32.0f, 32.0f));
        float smoothHeadYaw = Mth.wrapDegrees(bot.getYHeadRot() + Mth.clamp(Mth.wrapDegrees(headYaw - bot.getYHeadRot()), -24.0f, 24.0f));
        float targetPitch = Mth.clamp((float) (-Math.toDegrees(Math.atan2(gazeY - bot.getEyeY(), Math.max(0.5, gDist)))), -40.0f, 40.0f);

        bot.setYRot(smoothBodyYaw);
        bot.setYHeadRot(smoothHeadYaw);
        bot.setXRot(bot.getXRot() + Mth.clamp(targetPitch - bot.getXRot(), -15.0f, 15.0f));

        // Borya's glide() & approach() throttle (decelerates cleanly on ice, sharp turns, and goal!)
        float throttle = (float) computeApproachThrottle(bot, level, st, move, horizDist);

        // Borya's exact jump rules:
        //  1. ASCEND early jump BEFORE hitting block lip (lift > 0.30 && horizDistSq < 1.96, WalkerEntity:2960!),
        //  2. SWIM upward buoyancy when below target water surface or climbing out onto bank (STEP_OUT),
        //  3. LADDER climb upward,
        //  4. Accidental 1-block collision bump recovery while onGround.
        double lift = BoryaTerrain.footHeight(level, move.to()) - bot.getY();
        boolean ascendJump = (move.kind() == BoryaMove.Kind.ASCEND && bot.onGround() && lift > 0.30 && horizDistSq < 1.96);
        boolean swimUp = bot.isInWater() && (bot.getY() < move.to().getY() - 0.20 || move.kind() == BoryaMove.Kind.STEP_OUT);
        boolean ladderUp = (move.kind() == BoryaMove.Kind.LADDER && move.to().getY() > move.from().getY() && bot.onClimbable());
        boolean bumpJump = bot.horizontalCollision && bot.onGround() && lift > 0.15;
        boolean needJump = ascendJump || swimUp || ladderUp || bumpJump;

        // Sprint on straight smooth stretches when throttle == 1.0 and not turning sharply
        boolean sprint = (throttle >= 0.99f)
                && !bot.isInWater()
                && (st.step + 1 < st.route.size())
                && (BoryaRoute.turnDegrees(move, st.route.move(st.step + 1)) < 35.0)
                && (move.kind() == BoryaMove.Kind.WALK || move.kind() == BoryaMove.Kind.DIAGONAL || move.kind() == BoryaMove.Kind.ASCEND);

        // STRICTLY sneak = false: NEVER trigger maybeBackOffFromEdge during walking!
        bot.applySimulatedInputs(throttle, 0.0f, needJump, sprint, false);
        return checkStuck(st, move);
    }

    /**
     * Ported directly from Borya WalkerEntity.leap(Move):
     * Aligns to exact takeoff edge via BoryaTerrain.footingReach(), checks lateral centering,
     * launches with sprint-jump momentum across the gap, and detects clean landing!
     */
    private TickStatus executeLeap(ChronicleBotEntity bot, ServerLevel level, MotorState st, BoryaMove move) {
        double lx = move.to().getX() + 0.5;
        double lz = move.to().getZ() + 0.5;
        double dx = lx - bot.getX();
        double dz = lz - bot.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);

        if (!st.leaping) {
            if (!bot.onGround()) {
                if (bot.isInWater()) {
                    return executeDrive(bot, level, st, move);
                }
                return checkStuck(st, move);
            }

            double fx = move.from().getX() + 0.5;
            double fz = move.from().getZ() + 0.5;
            double lineX = lx - fx;
            double lineZ = lz - fz;
            double lineLen = Math.sqrt(lineX * lineX + lineZ * lineZ);
            double ux = lineLen < 1.0E-4 ? 0.0 : lineX / lineLen;
            double uz = lineLen < 1.0E-4 ? 0.0 : lineZ / lineLen;

            double offX = bot.getX() - fx;
            double offZ = bot.getZ() - fz;
            double along = offX * ux + offZ * uz;
            double side = -offX * uz + offZ * ux;

            double edge = Math.max(0.0, BoryaTerrain.footingReach(level, move.from(), ux, uz) + 0.20 - 0.15);
            boolean crooked = Math.abs(side) > 0.22;

            // Walk cleanly toward takeoff edge before jumping
            if ((crooked || flat > 2.4) && along < edge) {
                double aimX = fx + ux * edge;
                double aimZ = fz + uz * edge;
                float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-(aimX - bot.getX()), aimZ - bot.getZ())));
                bot.setYRot(yaw);
                bot.setYHeadRot(yaw);
                bot.applySimulatedInputs(0.85f, 0.0f, false, true, false);
                return checkStuck(st, move);
            }

            // Launch jump / drop!
            float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
            bot.setYRot(yaw);
            bot.setYHeadRot(yaw);

            boolean isDrop = move.kind() == BoryaMove.Kind.DROP;
            st.leaping = true;
            st.leftGround = false;
            st.airTicks = 0;
            st.leapUx = ux;
            st.leapUz = uz;

            // Pure input-driven sprint-jump takeoff (native travel(Vec3) handles velocity & gravity!)
            bot.applySimulatedInputs(1.0f, 0.0f, !isDrop, true, false);
            return TickStatus.MOVING;
        }

        // In flight across the gap
        st.airTicks++;
        if (!bot.onGround()) {
            st.leftGround = true;
        }

        float airYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
        bot.setYRot(airYaw);
        bot.setYHeadRot(airYaw);
        bot.applySimulatedInputs(flat > 0.35 ? 1.0f : 0.0f, 0.0f, bot.isInWater(), true, false);

        if ((bot.onGround() || bot.isInWater()) && st.airTicks > 2 && st.leftGround) {
            st.leaping = false;
            if (flat < 0.85) {
                st.step++;
                st.stuckTicks = 0;
                return (st.step >= st.route.size()) ? TickStatus.ARRIVED : TickStatus.MOVING;
            }
            // Missed landing slightly -> blame edge and replan from actual landing block!
            st.bannedEdges.add(move.asLeap());
            return TickStatus.STUCK_NEED_REPATH;
        }

        if (st.airTicks > 40) {
            st.leaping = false;
            st.bannedEdges.add(move.asLeap());
            return TickStatus.STUCK_NEED_REPATH;
        }
        return TickStatus.MOVING;
    }

    /**
     * Ported from Borya WalkerEntity.approach() & glide() + nextStop():
     * Decelerates smoothly on slippery ice (> 0.61), sharp >= 60 deg turns, and final cell!
     */
    private static double computeApproachThrottle(
            ChronicleBotEntity bot,
            ServerLevel level,
            MotorState st,
            BoryaMove move,
            double horizDist
    ) {
        // Ice glide coasting check (Borya glide())
        if (bot.onGround() && !bot.isInWater()) {
            double friction = level.getBlockState(bot.getBlockPosBelowThatAffectsMyMovement()).getBlock().getFriction();
            if (friction > BoryaTerrain.SLIPPERY) {
                double keep = friction * 0.91;
                double[] stop = findNextStopDistance(bot, st);
                if (stop != null) {
                    double allowed = stop[1] + stop[0] * (1.0 - keep) / keep;
                    if (bot.getDeltaMovement().horizontalDistance() > allowed) {
                        return 0.0;
                    }
                }
            }
        }

        if (st.step < st.route.size() - 1) {
            double turn = BoryaRoute.turnDegrees(move, st.route.move(st.step + 1));
            if (turn >= 75.0 && horizDist < 0.9) {
                return 0.65;
            }
            return 1.0;
        }
        if (horizDist >= 0.9) {
            return 1.0;
        }
        double part = (horizDist - 0.35) / 0.55;
        return Mth.clamp(0.45 + 0.55 * part, 0.45, 1.0);
    }

    private static double[] findNextStopDistance(ChronicleBotEntity bot, MotorState st) {
        double lastX = bot.getX();
        double lastZ = bot.getZ();
        double along = 0.0;
        for (int i = st.step; i < st.route.size() && i < st.step + 6; i++) {
            BoryaMove m = st.route.move(i);
            if (m.kind() == BoryaMove.Kind.JUMP || m.kind() == BoryaMove.Kind.DROP) return null;
            double tx = m.to().getX() + 0.5;
            double tz = m.to().getZ() + 0.5;
            along += Math.hypot(tx - lastX, tz - lastZ);
            lastX = tx;
            lastZ = tz;
            if (along > 5.0) return null;
            if (i == st.route.size() - 1) return new double[]{along, 0.0};
            double turn = BoryaRoute.turnDegrees(m, st.route.move(i + 1));
            if (turn >= 60.0) return new double[]{along, 0.04};
            if (turn >= 25.0) return new double[]{along, 0.12};
        }
        return null;
    }

    private static boolean shouldBrakeOnDescend(MotorState st) {
        if (st.step + 1 >= st.route.size()) return true;
        BoryaMove cur = st.route.move(st.step);
        BoryaMove next = st.route.move(st.step + 1);
        if (next.kind() != BoryaMove.Kind.WALK && next.kind() != BoryaMove.Kind.DESCEND) return true;
        return BoryaRoute.turnDegrees(cur, next) > 25.0;
    }

    private static boolean hasReached(ChronicleBotEntity bot, ServerLevel level, BoryaMove move) {
        double dx = (move.to().getX() + 0.5) - bot.getX();
        double dz = (move.to().getZ() + 0.5) - bot.getZ();
        double dy = BoryaTerrain.footHeight(level, move.to()) - bot.getY();
        double horizSq = dx * dx + dz * dz;
        double thresholdSq = (move.kind() == BoryaMove.Kind.ASCEND || move.kind() == BoryaMove.Kind.PILLAR) ? 0.34 : 0.48;
        return horizSq < thresholdSq && Math.abs(dy) < 0.75;
    }

    private static TickStatus checkStuck(MotorState st, BoryaMove move) {
        if (++st.stuckTicks > MAX_STUCK_TICKS) {
            if (st.bannedEdges.size() > 24) {
                st.bannedEdges.clear();
            }
            st.bannedEdges.add(move.asLeap());
            st.stuckTicks = 0;
            return TickStatus.STUCK_NEED_REPATH;
        }
        return TickStatus.MOVING;
    }

    private static void aimHeadAt(ChronicleBotEntity bot, double x, double y, double z) {
        double dx = x - bot.getX();
        double dy = y - bot.getEyeY();
        double dz = z - bot.getZ();
        float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
        float pitch = Mth.clamp((float) (-Math.toDegrees(Math.atan2(dy, Math.max(0.1, Math.hypot(dx, dz))))), -85.0f, 85.0f);
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.setXRot(pitch);
    }

    private static boolean tickWaterBucketMlgReflex(ChronicleBotEntity bot) {
        if (bot.isFallFlying() || bot.fallDistance < 5.0f) return false;
        ServerLevel level = bot.serverLevel();
        BlockPos impact = BlockPos.containing(bot.getX(), bot.getY() - 2.2, bot.getZ());
        if (level.getBlockState(impact).isAir()) return false;
        var inv = bot.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).is(Items.WATER_BUCKET)) {
                inv.selected = i;
                bot.setXRot(88.5f);
                BlockPos waterSpot = impact.above();
                if (level.getBlockState(waterSpot).isAir()) {
                    level.setBlock(waterSpot, Blocks.WATER.defaultBlockState(), 3);
                    inv.setItem(i, new ItemStack(Items.BUCKET));
                    bot.swing(InteractionHand.MAIN_HAND, true);
                    bot.fallDistance = 0.0f;
                    return true;
                }
            }
        }
        return false;
    }

    private static void selectOptimalToolFor(ChronicleBotEntity bot, BlockState state) {
        var inv = bot.getInventory();
        int bestSlot = inv.selected;
        float bestSpeed = inv.getSelected().getDestroySpeed(state);
        for (int i = 0; i < 9; i++) {
            float s = inv.getItem(i).getDestroySpeed(state);
            if (s > bestSpeed) {
                bestSpeed = s;
                bestSlot = i;
            }
        }
        inv.selected = bestSlot;
    }

    private static ItemStack takeDisposableBlock(ChronicleBotEntity bot, boolean allowFalling) {
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(Items.COBBLESTONE) || s.is(Items.DIRT) || s.is(Items.COBBLED_DEEPSLATE)
                    || s.is(Items.OAK_PLANKS) || s.is(Items.SPRUCE_PLANKS) || s.is(Items.BIRCH_PLANKS)) {
                ItemStack single = s.copyWithCount(1);
                s.shrink(1);
                return single;
            }
            if (allowFalling && (s.is(Items.SAND) || s.is(Items.RED_SAND) || s.is(Items.GRAVEL))) {
                ItemStack single = s.copyWithCount(1);
                s.shrink(1);
                return single;
            }
        }
        return ItemStack.EMPTY;
    }

    private static net.minecraft.world.level.block.Block blockForItem(ItemStack stack) {
        if (stack.is(Items.DIRT)) return Blocks.DIRT;
        if (stack.is(Items.SAND)) return Blocks.SAND;
        if (stack.is(Items.RED_SAND)) return Blocks.RED_SAND;
        if (stack.is(Items.GRAVEL)) return Blocks.GRAVEL;
        if (stack.is(Items.OAK_PLANKS)) return Blocks.OAK_PLANKS;
        if (stack.is(Items.SPRUCE_PLANKS)) return Blocks.SPRUCE_PLANKS;
        if (stack.is(Items.BIRCH_PLANKS)) return Blocks.BIRCH_PLANKS;
        if (stack.is(Items.COBBLED_DEEPSLATE)) return Blocks.COBBLED_DEEPSLATE;
        return Blocks.COBBLESTONE;
    }

    private static boolean consumeDisposableBlock(ChronicleBotEntity bot) {
        return !takeDisposableBlock(bot, true).isEmpty();
    }
}
