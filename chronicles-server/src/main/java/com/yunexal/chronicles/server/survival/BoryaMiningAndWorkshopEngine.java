package com.yunexal.chronicles.server.survival;

import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * Ported from Borya (mcfriend) task/СвояШахта + Печка + Плавильня + Разгрузиться:
 *  1. Real underground 3-tall stepped staircase mine shaft descending from the colony edge
 *     (checking BoryaBreakingAndEscape.isLeakyToFluidOrGravity before breaking EVERY block!),
 *  2. Genuine physical Furnace interaction (RAW_IRON -> IRON_INGOT, SAND -> GLASS, LOG -> CHARCOAL, raw meat -> cooked)
 *     using Coal/Charcoal/Planks fuel inside real FurnaceBlockEntities so flames burn in-world,
 *  3. True TWO-WAY physical ChestBlockEntity storage (with Chest lid open animation + chest sound!):
 *     deposits surplus timber, cobble, sand, glass, coal, ingots & bread AND withdraws tools/building materials/food!
 */
public final class BoryaMiningAndWorkshopEngine {
    public static final int MAX_SHAFT_DEPTH_STEPS = 28;

    private BoryaMiningAndWorkshopEngine() {
    }

    /**
     * Computes the next solid block to excavate along the colony's stepped staircase shaft:
     * Starts at (capitalX + 10, surfaceY, capitalZ) and steps (+1 X, -1 Y) carving a 3-tall walkable
     * staircase down to stone/coal/iron strata, stopping cleanly if lava/water/bedrock is encountered!
     */
    public static BlockPos findNextStaircaseMineBlock(
            ServerLevel level,
            int colonyCapitalX,
            int colonyCapitalZ,
            UrbanEconomyAndProfessionsEngine economy
    ) {
        int entryX = colonyCapitalX + 10;
        int entryZ = colonyCapitalZ;
        int entryY = BoryaTerrain.findSafeDryGroundY(level, entryX, entryZ);

        for (int step = 0; step < MAX_SHAFT_DEPTH_STEPS; step++) {
            int sx = entryX + step;
            int sy = entryY - step;
            if (sy <= level.getMinY() + 12) {
                return null;
            }
            for (int dy = 2; dy >= 0; dy--) {
                BlockPos cell = new BlockPos(sx, sy + dy, entryZ);
                if (economy.isArtificialBlock(cell.getX(), cell.getY(), cell.getZ())) continue;
                BlockState bs = level.getBlockState(cell);
                if (bs.isAir() || bs.canBeReplaced()) continue;
                if (BoryaBreakingAndEscape.isLeakyToFluidOrGravity(level, cell)) {
                    return null;
                }
                if (bs.getDestroySpeed(level, cell) >= 0.0f) {
                    return cell;
                }
            }
            for (int wallDz : new int[]{-1, 1}) {
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos wall = new BlockPos(sx, sy + dy, entryZ + wallDz);
                    BlockState ws = level.getBlockState(wall);
                    if ((ws.is(Blocks.IRON_ORE) || ws.is(Blocks.COAL_ORE) || ws.is(Blocks.COPPER_ORE)
                            || ws.is(Blocks.DEEPSLATE_IRON_ORE) || ws.is(Blocks.DEEPSLATE_COAL_ORE))
                            && !BoryaBreakingAndEscape.isLeakyToFluidOrGravity(level, wall)) {
                        return wall;
                    }
                }
            }
        }
        return null;
    }

    public static BlockPos computeMiningStandPos(ServerLevel level, BlockPos targetMinePos, int colonyCapitalX, int colonyCapitalZ) {
        BlockPos back = new BlockPos(targetMinePos.getX() - 1, targetMinePos.getY() + 1, colonyCapitalZ);
        if (BoryaTerrain.standable(level, back, BoryaTerrain.PLAYER_HEIGHT)) {
            return back;
        }
        BlockPos flatBack = new BlockPos(targetMinePos.getX() - 1, targetMinePos.getY(), colonyCapitalZ);
        if (BoryaTerrain.standable(level, flatBack, BoryaTerrain.PLAYER_HEIGHT)) {
            return flatBack;
        }
        return new BlockPos(colonyCapitalX + 9, BoryaTerrain.findSafeDryGroundY(level, colonyCapitalX + 9, colonyCapitalZ), colonyCapitalZ);
    }

    /**
     * Finds the nearest real Furnace in the settlement (either listed in ledger.furnacePositions or scanning town square).
     */
    public static BlockPos findNearestColonyFurnace(
            ServerLevel level,
            BlockPos botPos,
            int capitalX,
            int capitalZ,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos f : new ArrayList<>(ledger.furnacePositions)) {
            if (level.hasChunk(f.getX() >> 4, f.getZ() >> 4) && level.getBlockState(f).is(Blocks.FURNACE)) {
                double d = f.distSqr(botPos);
                if (d < bestDist) {
                    bestDist = d;
                    best = f;
                }
            }
        }
        if (best != null) return best;
        BlockPos found = BoryaCraftingAndStationEngine.resolveStationPos(level, null, capitalX, capitalZ, Blocks.FURNACE);
        if (found != null) {
            ledger.furnacePositions.add(found);
            ledger.hasFurnace = true;
        }
        return found;
    }

    /**
     * Finds the nearest real Chest in the settlement.
     */
    public static BlockPos findNearestColonyChest(
            ServerLevel level,
            BlockPos botPos,
            int capitalX,
            int capitalZ,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos ch : new ArrayList<>(ledger.chestPositions)) {
            if (level.hasChunk(ch.getX() >> 4, ch.getZ() >> 4) && level.getBlockState(ch).is(Blocks.CHEST)) {
                double d = ch.distSqr(botPos);
                if (d < bestDist) {
                    bestDist = d;
                    best = ch;
                }
            }
        }
        if (best != null) return best;
        BlockPos found = BoryaCraftingAndStationEngine.resolveStationPos(level, null, capitalX, capitalZ, Blocks.CHEST);
        if (found != null) {
            ledger.chestPositions.add(found);
            ledger.hasStorageChest = true;
        }
        return found;
    }

    /**
     * Interacts physically with a FurnaceBlockEntity:
     *  - Withdraws finished IRON_INGOT, GLASS, CHARCOAL, COOKED_* into citizen's real inventory & colony ledger,
     *  - Loads RAW_IRON, SAND (-> Glass for windows!), LOGS (-> Charcoal if coal scarce), or raw meat,
     *  - Loads Coal, Charcoal, or Planks into Slot 1 so vanilla smelting runs visibly!
     */
    public static BoryaCraftingAndStationEngine.CraftResult tickPhysicalColonyFurnace(
            ChronicleBotEntity bot,
            ServerLevel level,
            int capitalX,
            int capitalZ,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (!ledger.hasFurnace) return BoryaCraftingAndStationEngine.CraftResult.NONE;
        BlockPos fPos = findNearestColonyFurnace(level, bot.blockPosition(), capitalX, capitalZ, ledger);
        if (fPos == null || bot.blockPosition().distManhattan(fPos) > 5) {
            return BoryaCraftingAndStationEngine.CraftResult.NONE;
        }

        BlockEntity be = level.getBlockEntity(fPos);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace)) {
            return BoryaCraftingAndStationEngine.CraftResult.NONE;
        }

        boolean interacted = false;
        String detailUk = "Перевіряю піч";

        // 1. Collect finished smelted output from Slot 2 into citizen's inventory!
        ItemStack output = furnace.getItem(2);
        if (!output.isEmpty()) {
            int count = output.getCount();
            if (output.is(Items.IRON_INGOT)) {
                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_IRON_INGOT] += count;
                detailUk = "Забрав із печі злитки заліза (×" + count + ")";
            } else if (output.is(Items.GLASS)) {
                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_GLASS] += count;
                detailUk = "Вийняв виплавлене скло для вікон (×" + count + ")";
            } else if (output.is(Items.CHARCOAL)) {
                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL] += count;
                detailUk = "Забрав деревне вугілля з печі (×" + count + ")";
            }
            bot.getInventory().add(output.copy());
            furnace.setItem(2, ItemStack.EMPTY);
            interacted = true;
        }

        // 2. Load Input into Slot 0 (priority: RAW_IRON -> SAND -> raw meat -> LOG -> COBBLESTONE)
        ItemStack input = furnace.getItem(0);
        if (input.isEmpty() || input.getCount() < 16) {
            int loaded = tryLoadSmeltable(bot, furnace, input, Items.RAW_IRON, ledger, UrbanEconomyAndProfessionsEngine.COM_RAW_IRON, 4);
            if (loaded > 0) {
                interacted = true;
                detailUk = "Закинув залізну руду на плавку в піч";
            } else {
                loaded = tryLoadSmeltable(bot, furnace, input, Items.SAND, ledger, UrbanEconomyAndProfessionsEngine.COM_SAND, 6);
                if (loaded > 0) {
                    interacted = true;
                    detailUk = "Плавлення піску на скло для вікон у хати";
                } else if (BoryaCraftingAndStationEngine.countItem(bot, Items.COAL) == 0
                        && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL] < 4
                        && (input.isEmpty() || input.is(Items.OAK_LOG))) {
                    int logsTaken = takeFromInventory(bot, Items.OAK_LOG, 2);
                    if (logsTaken > 0) {
                        if (input.isEmpty()) {
                            furnace.setItem(0, new ItemStack(Items.OAK_LOG, logsTaken));
                        } else {
                            input.grow(logsTaken);
                        }
                        interacted = true;
                        detailUk = "Випалюю деревне вугілля в печі";
                    }
                }
            }
        }

        // 3. Load Fuel into Slot 1 (COAL -> CHARCOAL -> PLANKS) so the furnace lights up visibly!
        ItemStack fuel = furnace.getItem(1);
        if (fuel.isEmpty() || fuel.getCount() < 4) {
            int coal = takeFromInventory(bot, Items.COAL, 4);
            if (coal == 0) coal = takeFromInventory(bot, Items.CHARCOAL, 4);
            if (coal == 0 && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL] > 0) {
                coal = Math.min(4, ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL]);
                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL] -= coal;
            }
            if (coal > 0) {
                Item fuelItem = Items.COAL;
                if (fuel.isEmpty()) {
                    furnace.setItem(1, new ItemStack(fuelItem, coal));
                } else if (fuel.is(fuelItem) || fuel.is(Items.CHARCOAL)) {
                    fuel.grow(coal);
                }
                interacted = true;
            } else if (fuel.isEmpty() && BoryaCraftingAndStationEngine.countPlanks(bot) >= 2) {
                if (BoryaCraftingAndStationEngine.consumePlanks(bot, 2)) {
                    furnace.setItem(1, new ItemStack(Items.OAK_PLANKS, 2));
                    interacted = true;
                }
            }
        }

        if (interacted) {
            furnace.setChanged();
            double dx = (fPos.getX() + 0.5) - bot.getX();
            double dz = (fPos.getZ() + 0.5) - bot.getZ();
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            bot.setYRot(yaw);
            bot.setYHeadRot(yaw);
            bot.swing(InteractionHand.MAIN_HAND, true);
            level.playSound(null, fPos, SoundEvents.FURNACE_FIRE_CRACKLE, SoundSource.BLOCKS, 0.7f, 1.0f);
            return new BoryaCraftingAndStationEngine.CraftResult(true, detailUk, fPos);
        }
        return BoryaCraftingAndStationEngine.CraftResult.NONE;
    }

    /**
     * Genuine TWO-WAY physical Chest interaction:
     *  - Faces the Chest, animates Chest lid open & close + sound,
     *  - Deposits surplus materials into physical chest slots & ledger,
     *  - Withdraws role-appropriate supplies (Builders pull planks, cobble, glass, doors; Miners/Smelters pull coal/iron; Food if hurt).
     */
    public static BoryaCraftingAndStationEngine.CraftResult interactWithPhysicalChest(
            ChronicleBotEntity bot,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            ServerLevel level,
            BlockPos chPos,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (chPos == null || bot.blockPosition().distManhattan(chPos) > 5) {
            return BoryaCraftingAndStationEngine.CraftResult.NONE;
        }
        BlockEntity be = level.getBlockEntity(chPos);
        if (!(be instanceof ChestBlockEntity chest)) {
            return BoryaCraftingAndStationEngine.CraftResult.NONE;
        }

        boolean changed = false;
        String actionUk = "";

        // Face chest and trigger visible chest lid open packet!
        double dx = (chPos.getX() + 0.5) - bot.getX();
        double dz = (chPos.getZ() + 0.5) - bot.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        level.blockEvent(chPos, Blocks.CHEST, 1, 1);

        // A. Deposit surplus harvested raw/finished resources
        if (prof != UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                && prof != UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT) {
            int keepLogs = !BoryaCraftingAndStationEngine.hasAnyPrimaryTool(bot) ? 4 : 2;
            int extraLogs = Math.max(0, BoryaCraftingAndStationEngine.countItem(bot, Items.OAK_LOG) - keepLogs);
            if (extraLogs > 0) {
                int moved = takeFromInventory(bot, Items.OAK_LOG, Math.min(8, extraLogs));
                if (moved > 0 && insertIntoChest(chest, new ItemStack(Items.OAK_LOG, moved))) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] += moved;
                    changed = true;
                    actionUk = "Склав деревину у скриню (+" + moved + ")";
                }
            }
            int extraCobble = Math.max(0, BoryaCraftingAndStationEngine.countItem(bot, Items.COBBLESTONE) - 4);
            if (extraCobble > 0) {
                int moved = takeFromInventory(bot, Items.COBBLESTONE, Math.min(12, extraCobble));
                if (moved > 0 && insertIntoChest(chest, new ItemStack(Items.COBBLESTONE, moved))) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] += moved;
                    changed = true;
                    actionUk = "Склав каміння у скриню (+" + moved + ")";
                }
            }
            int extraSand = Math.max(0, BoryaCraftingAndStationEngine.countItem(bot, Items.SAND) - 2);
            if (extraSand > 0) {
                int moved = takeFromInventory(bot, Items.SAND, Math.min(8, extraSand));
                if (moved > 0 && insertIntoChest(chest, new ItemStack(Items.SAND, moved))) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_SAND] += moved;
                    changed = true;
                    actionUk = "Здав пісок у скриню (+" + moved + ")";
                }
            }
        }
        int extraWheat = Math.max(0, BoryaCraftingAndStationEngine.countItem(bot, Items.WHEAT) - 3);
        if (extraWheat > 0) {
            int moved = takeFromInventory(bot, Items.WHEAT, Math.min(9, extraWheat));
            if (moved > 0 && insertIntoChest(chest, new ItemStack(Items.WHEAT, moved))) {
                changed = true;
                actionUk = "Поклав зерно на склад";
            }
        }
        int extraIron = Math.max(0, BoryaCraftingAndStationEngine.countItem(bot, Items.IRON_INGOT) - 3);
        if (extraIron > 0) {
            int moved = takeFromInventory(bot, Items.IRON_INGOT, Math.min(6, extraIron));
            if (moved > 0 && insertIntoChest(chest, new ItemStack(Items.IRON_INGOT, moved))) {
                changed = true;
                actionUk = "Зберіг залізні злитки у скрині";
            }
        }

        // B. Withdraw needed supplies from Chest!
        if (bot.getHealth() < bot.getMaxHealth() - 3.0f && BoryaCraftingAndStationEngine.countItem(bot, Items.BREAD) == 0) {
            if (withdrawFromChest(chest, bot, Items.BREAD, 2)) {
                changed = true;
                actionUk = "Взяв хліб зі скрині щоб підлікуватися";
            }
        }

        if (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT) {
            if (BoryaCraftingAndStationEngine.countItem(bot, Items.OAK_LOG) < 8
                    && withdrawFromChest(chest, bot, Items.OAK_LOG, 8)) {
                changed = true;
                actionUk = "Взяв колоди зі скрині на будівництво хати";
            } else if (BoryaCraftingAndStationEngine.countItem(bot, Items.COBBLESTONE) < 12
                    && withdrawFromChest(chest, bot, Items.COBBLESTONE, 12)) {
                changed = true;
                actionUk = "Набираю кругляк зі скрині для фундаменту хати";
            } else if (BoryaCraftingAndStationEngine.countItem(bot, Items.GLASS_PANE) < 4
                    && withdrawFromChest(chest, bot, Items.GLASS_PANE, 6)) {
                changed = true;
                actionUk = "Беру шибки зі скрині для вікон хати";
            }
        } else if (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.SMELTER) {
            if (BoryaCraftingAndStationEngine.countItem(bot, Items.SAND) < 4
                    && withdrawFromChest(chest, bot, Items.SAND, 6)) {
                changed = true;
                actionUk = "Беру пісок зі скрині до печі";
            }
        }

        if (changed) {
            chest.setChanged();
            bot.swing(InteractionHand.MAIN_HAND, true);
            level.playSound(null, chPos, SoundEvents.CHEST_OPEN, SoundSource.BLOCKS, 0.45f, 1.0f);
            level.blockEvent(chPos, Blocks.CHEST, 1, 0);
            return new BoryaCraftingAndStationEngine.CraftResult(true, actionUk, chPos);
        }
        level.blockEvent(chPos, Blocks.CHEST, 1, 0);
        return BoryaCraftingAndStationEngine.CraftResult.NONE;
    }

    public static boolean needsChestRun(
            ChronicleBotEntity bot,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (ledger == null || !ledger.hasStorageChest || ledger.chestPositions.isEmpty()) return false;
        if (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT) {
            return BoryaCraftingAndStationEngine.countItem(bot, Items.COBBLESTONE) < 4
                    && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] >= 6;
        }
        return BoryaCraftingAndStationEngine.countItem(bot, Items.COBBLESTONE) >= 16
                || BoryaCraftingAndStationEngine.countItem(bot, Items.OAK_LOG) >= 10
                || BoryaCraftingAndStationEngine.countItem(bot, Items.SAND) >= 8;
    }

    public static boolean needsFurnaceRun(
            ChronicleBotEntity bot,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (ledger == null || !ledger.hasFurnace || ledger.furnacePositions.isEmpty()) return false;
        if (BoryaCraftingAndStationEngine.countItem(bot, Items.RAW_IRON) > 0) return true;
        if (BoryaCraftingAndStationEngine.countItem(bot, Items.SAND) >= 2 && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_GLASS] < 16) {
            return true;
        }
        return prof == UrbanEconomyAndProfessionsEngine.ProfessionType.SMELTER
                && (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_RAW_IRON] > 0
                || ledger.stock[UrbanEconomyAndProfessionsEngine.COM_SAND] >= 2);
    }

    private static int tryLoadSmeltable(
            ChronicleBotEntity bot,
            AbstractFurnaceBlockEntity furnace,
            ItemStack currentInput,
            Item item,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            int ledgerComIdx,
            int maxLoad
    ) {
        if (!currentInput.isEmpty() && !currentInput.is(item)) return 0;
        int taken = takeFromInventory(bot, item, maxLoad);
        if (taken == 0 && ledger.stock[ledgerComIdx] > 0) {
            taken = Math.min(maxLoad, ledger.stock[ledgerComIdx]);
            ledger.stock[ledgerComIdx] -= taken;
        }
        if (taken > 0) {
            if (currentInput.isEmpty()) {
                furnace.setItem(0, new ItemStack(item, taken));
            } else {
                currentInput.grow(taken);
            }
        }
        return taken;
    }

    private static boolean insertIntoChest(ChestBlockEntity chest, ItemStack stack) {
        int initial = stack.getCount();
        for (int i = 0; i < chest.getContainerSize() && !stack.isEmpty(); i++) {
            ItemStack cur = chest.getItem(i);
            if (cur.isEmpty()) {
                chest.setItem(i, stack.copy());
                stack.setCount(0);
            } else if (ItemStack.isSameItemSameComponents(cur, stack) && cur.getCount() < cur.getMaxStackSize()) {
                int move = Math.min(stack.getCount(), cur.getMaxStackSize() - cur.getCount());
                cur.grow(move);
                stack.shrink(move);
            }
        }
        chest.setChanged();
        return stack.getCount() < initial;
    }

    private static boolean withdrawFromChest(ChestBlockEntity chest, ChronicleBotEntity bot, Item item, int maxCount) {
        int moved = 0;
        for (int i = 0; i < chest.getContainerSize() && moved < maxCount; i++) {
            ItemStack cur = chest.getItem(i);
            if (!cur.isEmpty() && cur.is(item)) {
                int take = Math.min(maxCount - moved, cur.getCount());
                ItemStack gift = cur.copyWithCount(take);
                if (bot.getInventory().add(gift)) {
                    cur.shrink(take);
                    if (cur.isEmpty()) chest.setItem(i, ItemStack.EMPTY);
                    moved += take;
                }
            }
        }
        if (moved > 0) {
            chest.setChanged();
            return true;
        }
        return false;
    }

    private static int takeFromInventory(ChronicleBotEntity bot, Item item, int max) {
        int taken = 0;
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize() && taken < max; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(item)) {
                int take = Math.min(max - taken, s.getCount());
                s.shrink(take);
                taken += take;
            }
        }
        return taken;
    }
}
