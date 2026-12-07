package com.yunexal.chronicles.server.rumors;

import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

import java.util.List;

/**
 * Physical Inter-City Couriers (Phase 8.5):
 * Long-range royal dispatches (alliance treaties, mobilization orders, siege pleas) NEVER travel
 * instantaneously! A physical Courier bot must ride a tamed Horse or glide via Elytra carrying a
 * physical Sealed Dispatch (Items.WRITTEN_BOOK).
 *
 * If bandits, monsters, or a human player intercept and kill the Courier en route, the Sealed Book
 * drops physically in the world and the destination capital NEVER receives the dispatch!
 */
public final class PhysicalCourierManager {
    public record RoyalDispatchMission(
            int courierAgentId,
            int originKingdomId,
            int targetKingdomId,
            int destX,
            int destZ,
            int attachedRumorId,
            String sealedTitle,
            String sealedBodyUk
    ) {}

    private final Int2ObjectOpenHashMap<RoyalDispatchMission> activeDispatches = new Int2ObjectOpenHashMap<>();

    public void assignCourierMission(
            RoyalDispatchMission mission,
            ChronicleBotEntity materializedBotOrNull
    ) {
        activeDispatches.put(mission.courierAgentId(), mission);
        if (materializedBotOrNull != null) {
            equipCourierDispatchAndMount(materializedBotOrNull, mission);
        }
    }

    public void equipCourierDispatchAndMount(ChronicleBotEntity courierBot, RoyalDispatchMission mission) {
        ItemStack book = new ItemStack(Items.WRITTEN_BOOK, 1);
        WrittenBookContent content = new WrittenBookContent(
                Filterable.passThrough(mission.sealedTitle()),
                "Королівська Канцелярія #" + mission.originKingdomId(),
                0,
                List.of(Filterable.passThrough(Component.literal(mission.sealedBodyUk()))),
                true
        );
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, content);
        courierBot.getInventory().setItem(0, book);

        // Spawn tamed, saddled courier steed if not airborne
        if (!courierBot.isPassenger() && !courierBot.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).is(Items.ELYTRA)) {
            ServerLevel level = courierBot.serverLevel();
            Horse horse = new Horse(EntityType.HORSE, level);
            horse.moveTo(courierBot.getX(), courierBot.getY(), courierBot.getZ(), courierBot.getYRot(), 0.0f);
            horse.setTamed(true);
            horse.equipSaddle(new ItemStack(Items.SADDLE), SoundSource.NEUTRAL);
            level.addFreshEntity(horse);
            courierBot.startRiding(horse, true);
        }
    }

    /**
     * Invoked when a Courier reaches within 16m of destination capital OR dies en route.
     */
    public boolean checkCourierArrival(
            int courierAgentId,
            double currentX,
            double currentZ,
            int targetRulerAgentId,
            AgentKnowledgeSoA knowledgeSoA,
            short currentGameDay
    ) {
        RoyalDispatchMission m = activeDispatches.get(courierAgentId);
        if (m == null) return false;
        double dx = currentX - m.destX();
        double dz = currentZ - m.destZ();
        if (dx * dx + dz * dz <= 256.0) {
            activeDispatches.remove(courierAgentId);
            if (targetRulerAgentId >= 0 && m.attachedRumorId() != GlobalRumorInternTable.NULL_RUMOR) {
                knowledgeSoA.learnRumor(targetRulerAgentId, m.attachedRumorId(), 100, currentGameDay);
            }
            return true;
        }
        return false;
    }

    public RoyalDispatchMission onCourierKilledIntercepted(int courierAgentId) {
        // Removing mission ensures the destination kingdom NEVER receives the message!
        return activeDispatches.remove(courierAgentId);
    }

    public int getActiveCourierCount() {
        return activeDispatches.size();
    }
}
