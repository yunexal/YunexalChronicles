package com.yunexal.chronicles.server.nms;

/**
 * Guard enforcing the non-negotiable architectural rule:
 * Zero teleportation-based movement (setPos() strictly prohibited during bot locomotion ticks).
 * Only initial spawn/LOD promotion placement may enter an explicit placement scope.
 */
public final class SimPhaseGuard {
    private static final ThreadLocal<Boolean> IN_LOCOMOTION_TICK = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private SimPhaseGuard() {
    }

    public static void enterLocomotionTick() {
        IN_LOCOMOTION_TICK.set(Boolean.TRUE);
    }

    public static void exitLocomotionTick() {
        IN_LOCOMOTION_TICK.set(Boolean.FALSE);
    }

    public static boolean isInLocomotionTick() {
        return Boolean.TRUE.equals(IN_LOCOMOTION_TICK.get());
    }
}
