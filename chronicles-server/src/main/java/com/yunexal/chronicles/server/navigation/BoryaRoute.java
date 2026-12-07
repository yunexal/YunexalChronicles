package com.yunexal.chronicles.server.navigation;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

import java.util.List;

/**
 * Ported from Borya (mcfriend) Route.java:
 * Immutable sequence of BoryaMoves with turn-angle inspection for Borya's glide() & approach() braking.
 */
public record BoryaRoute(
        List<BoryaMove> moves,
        boolean reached,
        int visited
) {
    public static final BoryaRoute NONE = new BoryaRoute(List.of(), false, 0);

    public boolean isEmpty() {
        return moves == null || moves.isEmpty();
    }

    public int size() {
        return moves == null ? 0 : moves.size();
    }

    public BoryaMove move(int index) {
        return moves.get(index);
    }

    public BlockPos target(int index) {
        return moves.get(index).to();
    }

    public static double turnDegrees(BoryaMove one, BoryaMove two) {
        double ax = one.to().getX() - one.from().getX();
        double az = one.to().getZ() - one.from().getZ();
        double bx = two.to().getX() - two.from().getX();
        double bz = two.to().getZ() - two.from().getZ();
        double a = Math.sqrt(ax * ax + az * az);
        double b = Math.sqrt(bx * bx + bz * bz);
        if (a < 1.0E-6 || b < 1.0E-6) {
            return 0.0;
        }
        double cos = Mth.clamp((ax * bx + az * bz) / (a * b), -1.0, 1.0);
        return Math.toDegrees(Math.acos(cos));
    }
}
