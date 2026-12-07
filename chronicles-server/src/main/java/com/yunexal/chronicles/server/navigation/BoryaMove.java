package com.yunexal.chronicles.server.navigation;

import net.minecraft.core.BlockPos;

import java.util.List;

/**
 * Ported directly from Borya (mcfriend) Move.java:
 * Atomic path edge connecting two discrete voxel feet positions with exact movement semantics,
 * cost (in ticks), and optional list of obstructing blocks to break along the move.
 */
public record BoryaMove(
        BlockPos from,
        BlockPos to,
        double cost,
        Kind kind,
        List<BlockPos> breaks
) {
    public enum Kind {
        WALK,
        DIAGONAL,
        ASCEND,
        DESCEND,
        JUMP,
        DROP,
        DIG,
        DOOR,
        SWIM,
        LADDER,
        BRIDGE,
        PILLAR,
        STEP_OUT
    }

    /**
     * Key for banned/failed edges in Borya's avoid memory (prevents retrying the same stuck obstacle!).
     */
    public record Leap(BlockPos from, BlockPos to) {}

    public BoryaMove(BlockPos from, BlockPos to, double cost, Kind kind) {
        this(from, to, cost, kind, List.of());
    }

    public BlockPos placedBlock() {
        return switch (kind) {
            case BRIDGE, STEP_OUT -> to.below();
            case PILLAR -> from;
            default -> null;
        };
    }

    public Leap asLeap() {
        return new Leap(from, to);
    }
}
