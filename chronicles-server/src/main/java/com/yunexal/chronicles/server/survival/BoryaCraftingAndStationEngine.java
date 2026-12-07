package com.yunexal.chronicles.server.survival;

import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.turing.TuringMicroBehaviorController;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

import java.util.List;

/**
 * Genuine Inventory & Physical Crafting-Table Engine:
 *  - Separates authentic 2x2 inventory crafts (Logs -> Planks, Planks -> Sticks, Crafting Table, Torches)
 *    from 3x3 Crafting Table recipes (Pickaxes, Axes, Shovels, Hoes, Swords, Chests, Furnaces, Doors, Stairs, Slabs,
 *    Glass Panes, Bread, Ladders, Shields, Iron Armor) which STRICTLY require standing next to a real Crafting Table!
 *  - Supports all vanilla log species (Oak, Spruce, Birch, Jungle, Acacia, Dark Oak, Mangrove, Cherry)
 *    using unified ItemTags.PLANKS & ItemTags.LOGS helpers.
 */
public final class BoryaCraftingAndStationEngine {

    public record CraftResult(boolean performed, String descriptionUk, BlockPos stationUsed) {
        public static final CraftResult NONE = new CraftResult(false, "", null);
    }

    private BoryaCraftingAndStationEngine() {
    }

    /**
     * Executes genuine 2x2 hand-crafting AND 3x3 physical Crafting Table recipes.
     * Also places crafted Crafting Table / Furnace / Chest when standing beside a clear dry plot!
     */
    public static CraftResult tickGenuineCraftingAndStations(
            ChronicleBotEntity bot,
            int agentId,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            KingdomGeopoliticsEngine.KingdomState colony,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            UrbanEconomyAndProfessionsEngine economy,
            TuringMicroBehaviorController turingMicro,
            ServerLevel level,
            long serverTick
    ) {
        if (colony == null || ledger == null) {
            return CraftResult.NONE;
        }
        var inv = bot.getInventory();

        // 1. 2x2 Hand-Crafting: convert any harvested LOGS -> matching PLANKS
        int planksCount = countPlanks(bot);
        if (countLogs(bot) >= 1 && (planksCount < 16 || !ledger.hasCraftingTable || !ledger.hasStorageChest)) {
            Item plankType = convertOneMatchingLogToPlanks(bot);
            if (plankType != null) {
                inv.add(new ItemStack(plankType, 4));
                return new CraftResult(true, "Розпилюю колоду в дошки (2×2 крафт)", null);
            }
        }

        // 2. 2x2 Hand-Crafting: Planks -> Sticks
        if (countItem(bot, Items.STICK) < 4 && countPlanks(bot) >= 2) {
            if (consumePlanks(bot, 2)) {
                inv.add(new ItemStack(Items.STICK, 4));
                return new CraftResult(true, "Стругаю палиці з дощок (2×2 крафт)", null);
            }
        }

        // 3. 2x2 Hand-Crafting: 4 Planks -> Crafting Table item
        if (!ledger.hasCraftingTable && !hasItem(bot, Items.CRAFTING_TABLE) && countPlanks(bot) >= 4) {
            if (consumePlanks(bot, 4)) {
                inv.add(new ItemStack(Items.CRAFTING_TABLE, 1));
                bot.swing(InteractionHand.MAIN_HAND, true);
                return new CraftResult(true, "Змайстрував верстак — шукаю місце біля центру колонії", null);
            }
        }

        // 4. Physical Placement of Crafting Table near town center ONLY when standing adjacent (dist <= 5)
        if (!ledger.hasCraftingTable && hasItem(bot, Items.CRAFTING_TABLE)) {
            BlockPos targetSpot = findPlacementSpotNearCenter(level, colony.capitalX, colony.capitalZ, 0, 0);
            if (targetSpot != null && bot.blockPosition().distManhattan(targetSpot) <= 5
                    && consumeItem(bot, Items.CRAFTING_TABLE, 1)) {
                level.setBlock(targetSpot, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);
                economy.markArtificialBlock(targetSpot.getX(), targetSpot.getY(), targetSpot.getZ());
                ledger.hasCraftingTable = true;
                ledger.craftingTablePos = targetSpot.immutable();
                ledger.builtBlocks += 2;
                level.playSound(null, targetSpot, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 1.0f, 1.0f);
                bot.swing(InteractionHand.MAIN_HAND, true);
                turingMicro.scheduleContextualChat(agentId, serverTick,
                        "Поставив верстак поселення! Тепер можемо кувати й майструвати по-справжньому.");
                return new CraftResult(true, "Поставив верстак на площі колонії!", targetSpot);
            }
        }

        // 5. 2x2 Hand-Crafting: Coal / Charcoal + Stick -> 4 Torches
        if (countItem(bot, Items.TORCH) < 8 && countItem(bot, Items.STICK) >= 1) {
            if (consumeItem(bot, Items.COAL, 1) || consumeItem(bot, Items.CHARCOAL, 1)) {
                consumeItem(bot, Items.STICK, 1);
                inv.add(new ItemStack(Items.TORCH, 4));
                return new CraftResult(true, "Роблю смолоскипи для освітлення хат і шахт", null);
            }
        }

        // Verify real physical Crafting Table proximity (<= 5 blocks Manhattan) before ANY 3x3 recipe!
        BlockPos tablePos = resolveStationPos(level, ledger.craftingTablePos, colony.capitalX, colony.capitalZ, Blocks.CRAFTING_TABLE);
        if (tablePos != null) {
            ledger.craftingTablePos = tablePos;
            ledger.hasCraftingTable = true;
        }
        boolean nearTable = (tablePos != null && bot.blockPosition().distManhattan(tablePos) <= 5);
        if (!nearTable) {
            return CraftResult.NONE;
        }

        // === 3x3 WORKBENCH RECIPES (Requires standing physically next to Crafting Table!) ===
        // 6a. Place Storage Chest if colony lacks one & bot has planks
        if (!ledger.hasStorageChest && !hasItem(bot, Items.CHEST) && countPlanks(bot) >= 8) {
            if (consumePlanks(bot, 8)) {
                inv.add(new ItemStack(Items.CHEST, 1));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Скрафтив скриню на верстаку для складу колонії", tablePos);
            }
        }
        if (hasItem(bot, Items.CHEST) && !ledger.hasStorageChest) {
            BlockPos chSpot = findPlacementSpotNearCenter(level, tablePos.getX(), tablePos.getZ(), -2, 0);
            if (chSpot != null && bot.blockPosition().distManhattan(chSpot) <= 5 && consumeItem(bot, Items.CHEST, 1)) {
                level.setBlock(chSpot, Blocks.CHEST.defaultBlockState(), 3);
                economy.markArtificialBlock(chSpot.getX(), chSpot.getY(), chSpot.getZ());
                ledger.hasStorageChest = true;
                ledger.chestPositions.add(chSpot.immutable());
                ledger.builtBlocks += 2;
                level.playSound(null, chSpot, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 1.0f, 1.0f);
                bot.swing(InteractionHand.MAIN_HAND, true);
                turingMicro.scheduleContextualChat(agentId, serverTick,
                        "Встановив спільну скриню колонії біля верстака!");
                return new CraftResult(true, "Поставив скриню біля верстака", chSpot);
            }
        }

        // 6b. Craft & Place Colony Furnace (8 Cobblestone)
        if (!ledger.hasFurnace && !hasItem(bot, Items.FURNACE) && countItem(bot, Items.COBBLESTONE) >= 8) {
            if (consumeItem(bot, Items.COBBLESTONE, 8)) {
                inv.add(new ItemStack(Items.FURNACE, 1));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Склав піч із 8 кругляків на верстаку!", tablePos);
            }
        }
        if (hasItem(bot, Items.FURNACE) && !ledger.hasFurnace) {
            BlockPos fSpot = findPlacementSpotNearCenter(level, tablePos.getX(), tablePos.getZ(), 2, 0);
            if (fSpot != null && bot.blockPosition().distManhattan(fSpot) <= 5 && consumeItem(bot, Items.FURNACE, 1)) {
                level.setBlock(fSpot, Blocks.FURNACE.defaultBlockState(), 3);
                economy.markArtificialBlock(fSpot.getX(), fSpot.getY(), fSpot.getZ());
                ledger.hasFurnace = true;
                ledger.furnacePositions.add(fSpot.immutable());
                ledger.builtBlocks += 2;
                level.playSound(null, fSpot, SoundEvents.STONE_PLACE, SoundSource.BLOCKS, 1.0f, 1.0f);
                bot.swing(InteractionHand.MAIN_HAND, true);
                turingMicro.scheduleContextualChat(agentId, serverTick,
                        "Поставив першу піч колонії! Несіть руду, пісок і вугілля!");
                return new CraftResult(true, "Встановив кам'яну піч біля майстерні", fSpot);
            }
        }

        // 7. Essential Tools Progression (Wood -> Stone -> Iron, INCLUDING SHOVELS for sand/dirt!)
        CraftResult toolCraft = craftRoleToolsAtTable(bot, level, tablePos, prof);
        if (toolCraft.performed()) {
            return toolCraft;
        }

        // 8. Architectural Building Components (Oak Doors, Stairs, Slabs, Glass Panes, Ladders, Chests)
        if ((prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT)
                && countPlanks(bot) >= 6) {
            if (countItem(bot, Items.OAK_DOOR) < 2 && consumePlanks(bot, 6)) {
                inv.add(new ItemStack(Items.OAK_DOOR, 3));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Майструю двері для нових хат", tablePos);
            }
            if (countItem(bot, Items.SPRUCE_STAIRS) < 16 && countPlanks(bot) >= 6 && consumePlanks(bot, 6)) {
                inv.add(new ItemStack(Items.SPRUCE_STAIRS, 4));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Випилюю сходи для покрівлі даху", tablePos);
            }
            if (countItem(bot, Items.SPRUCE_SLAB) < 8 && countPlanks(bot) >= 3 && consumePlanks(bot, 3)) {
                inv.add(new ItemStack(Items.SPRUCE_SLAB, 6));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Нарізаю плити для гребеня даху", tablePos);
            }
        }

        if (countItem(bot, Items.GLASS) >= 6 && countItem(bot, Items.GLASS_PANE) < 16) {
            if (consumeItem(bot, Items.GLASS, 6)) {
                inv.add(new ItemStack(Items.GLASS_PANE, 16));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Ріжу виплавлене скло у віконні шибки", tablePos);
            }
        }

        // 9. Wheat -> Bread
        if (countItem(bot, Items.WHEAT) >= 3 && consumeItem(bot, Items.WHEAT, 3)) {
            inv.add(new ItemStack(Items.BREAD, 1));
            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_BREAD] += 1;
            performWorkbenchSwing(bot, level, tablePos);
            return new CraftResult(true, "Випікаю свіжий хліб із зерна", tablePos);
        }

        // 10. Iron Gear & Heraldic Shield
        int iron = countItem(bot, Items.IRON_INGOT);
        if (iron >= 1) {
            boolean isGuard = (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                    || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD);
            if (isGuard && !hasItem(bot, Items.IRON_SWORD) && iron >= 2 && countItem(bot, Items.STICK) >= 1) {
                if (consumeItem(bot, Items.IRON_INGOT, 2) && consumeItem(bot, Items.STICK, 1)) {
                    inv.setItem(0, new ItemStack(Items.IRON_SWORD));
                    inv.selected = 0;
                    performWorkbenchSwing(bot, level, tablePos);
                    return new CraftResult(true, "Кую залізний меч для варти", tablePos);
                }
            }
            if (isGuard && bot.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty() && iron >= 1 && countPlanks(bot) >= 6) {
                if (consumeItem(bot, Items.IRON_INGOT, 1) && consumePlanks(bot, 6)) {
                    bot.setItemSlot(EquipmentSlot.OFFHAND, colony != null ? buildShieldForColony(level, colony) : new ItemStack(Items.SHIELD));
                    performWorkbenchSwing(bot, level, tablePos);
                    return new CraftResult(true, "Збираю щит для оборони", tablePos);
                }
            }
            if (isGuard && bot.getItemBySlot(EquipmentSlot.CHEST).isEmpty() && iron >= 8) {
                if (consumeItem(bot, Items.IRON_INGOT, 8)) {
                    bot.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                    performWorkbenchSwing(bot, level, tablePos);
                    return new CraftResult(true, "Кую залізний нагрудник", tablePos);
                }
            }
            if (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.MINER && !hasItem(bot, Items.IRON_PICKAXE)
                    && iron >= 3 && countItem(bot, Items.STICK) >= 2) {
                if (consumeItem(bot, Items.IRON_INGOT, 3) && consumeItem(bot, Items.STICK, 2)) {
                    inv.setItem(0, new ItemStack(Items.IRON_PICKAXE));
                    inv.selected = 0;
                    performWorkbenchSwing(bot, level, tablePos);
                    return new CraftResult(true, "Кую залізне кайло на верстаку", tablePos);
                }
            }
        }

        // Deposit harvested wood/cobble to settlement chest if chest exists, or let MiningEngine handle physical chest
        if (ledger.hasStorageChest && bot.blockPosition().distManhattan(tablePos) <= 5) {
            List<BlockPos> chests = ledger.chestPositions;
            for (BlockPos chPos : chests) {
                BlockEntity be = level.getBlockEntity(chPos);
                if (be instanceof ChestBlockEntity) {
                    return BoryaMiningAndWorkshopEngine.interactWithPhysicalChest(bot, prof, level, chPos, ledger);
                }
            }
        }
        return CraftResult.NONE;
    }

    private static CraftResult craftRoleToolsAtTable(
            ChronicleBotEntity bot,
            ServerLevel level,
            BlockPos tablePos,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof
    ) {
        var inv = bot.getInventory();
        int sticks = countItem(bot, Items.STICK);
        int planks = countPlanks(bot);
        int cobble = countItem(bot, Items.COBBLESTONE);
        if (sticks < 2) return CraftResult.NONE;

        // Upgrade or craft primary tool + shovel!
        if (!hasAnyShovel(bot) && cobble >= 1 && sticks >= 2) {
            if (consumeItem(bot, Items.COBBLESTONE, 1) && consumeItem(bot, Items.STICK, 2)) {
                inv.add(new ItemStack(Items.STONE_SHOVEL));
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Роблю кам'яну лопату для піску й фундаментів", tablePos);
            }
        }

        if (!hasStoneOrBetterPrimaryTool(bot, prof) && cobble >= 3 && sticks >= 2) {
            Item target = switch (prof) {
                case LUMBERJACK, BUILDER -> Items.STONE_AXE;
                case GUARD, AIRBORNE_GUARD -> Items.STONE_SWORD;
                case FARMER -> Items.STONE_HOE;
                default -> Items.STONE_PICKAXE;
            };
            int needCobble = (target == Items.STONE_SWORD || target == Items.STONE_HOE) ? 2 : 3;
            int needSticks = (target == Items.STONE_SWORD) ? 1 : 2;
            if (cobble >= needCobble && sticks >= needSticks
                    && consumeItem(bot, Items.COBBLESTONE, needCobble) && consumeItem(bot, Items.STICK, needSticks)) {
                inv.setItem(0, new ItemStack(target));
                inv.selected = 0;
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Скрафтив кам'яний інструмент на верстаку", tablePos);
            }
        }

        if (!hasAnyPrimaryTool(bot) && planks >= 3 && sticks >= 2) {
            Item target = switch (prof) {
                case LUMBERJACK, BUILDER -> Items.WOODEN_AXE;
                case GUARD, AIRBORNE_GUARD -> Items.WOODEN_SWORD;
                case FARMER -> Items.WOODEN_HOE;
                default -> Items.WOODEN_PICKAXE;
            };
            int needPlanks = (target == Items.WOODEN_SWORD || target == Items.WOODEN_HOE) ? 2 : 3;
            int needSticks = (target == Items.WOODEN_SWORD) ? 1 : 2;
            if (consumePlanks(bot, needPlanks) && consumeItem(bot, Items.STICK, needSticks)) {
                inv.setItem(0, new ItemStack(target));
                inv.selected = 0;
                performWorkbenchSwing(bot, level, tablePos);
                return new CraftResult(true, "Майструю дерев'яний інструмент біля верстака", tablePos);
            }
        }

        if (!hasAnyShovel(bot) && planks >= 1 && sticks >= 2 && consumePlanks(bot, 1) && consumeItem(bot, Items.STICK, 2)) {
            inv.add(new ItemStack(Items.WOODEN_SHOVEL));
            performWorkbenchSwing(bot, level, tablePos);
            return new CraftResult(true, "Скрафтив дерев'яну лопату", tablePos);
        }

        return CraftResult.NONE;
    }

    public static boolean needsToVisitCraftingTable(
            ChronicleBotEntity bot,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (ledger == null || !ledger.hasCraftingTable || ledger.craftingTablePos == null) return false;
        int sticks = countItem(bot, Items.STICK);
        int planks = countPlanks(bot);
        int cobble = countItem(bot, Items.COBBLESTONE);
        if (!ledger.hasStorageChest && planks >= 8) return true;
        if (!ledger.hasFurnace && cobble >= 8) return true;
        if (!hasAnyPrimaryTool(bot) && planks >= 3 && sticks >= 2) return true;
        if (!hasStoneOrBetterPrimaryTool(bot, prof) && cobble >= 3 && sticks >= 2) return true;
        if (countItem(bot, Items.WHEAT) >= 3) return true;
        if (countItem(bot, Items.GLASS) >= 6) return true;
        if ((prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT)
                && planks >= 6
                && (countItem(bot, Items.OAK_DOOR) < 1 || countItem(bot, Items.SPRUCE_STAIRS) < 8)) {
            return true;
        }
        return countItem(bot, Items.IRON_INGOT) >= 3 && prof == UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD;
    }

    private static void performWorkbenchSwing(ChronicleBotEntity bot, ServerLevel level, BlockPos tablePos) {
        double dx = (tablePos.getX() + 0.5) - bot.getX();
        double dz = (tablePos.getZ() + 0.5) - bot.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.swing(InteractionHand.MAIN_HAND, true);
        level.playSound(null, tablePos, SoundEvents.WOODEN_BUTTON_CLICK_ON, SoundSource.BLOCKS, 0.5f, 1.15f);
    }

    private static ItemStack buildShieldForColony(ServerLevel level, KingdomGeopoliticsEngine.KingdomState colony) {
        ItemStack s = new ItemStack(Items.SHIELD);
        s.set(net.minecraft.core.component.DataComponents.BASE_COLOR, colony.primaryColor);
        return s;
    }

    public static BlockPos resolveStationPos(
            ServerLevel level,
            BlockPos cached,
            int centerX,
            int centerZ,
            net.minecraft.world.level.block.Block block
    ) {
        if (cached != null && level.hasChunk(cached.getX() >> 4, cached.getZ() >> 4)
                && level.getBlockState(cached).is(block)) {
            return cached;
        }
        if (!level.hasChunk(centerX >> 4, centerZ >> 4)) return null;
        int cy = BoryaTerrain.findSafeDryGroundY(level, centerX, centerZ);
        for (int dy = -3; dy <= 5; dy++) {
            for (int dx = -10; dx <= 10; dx++) {
                for (int dz = -10; dz <= 10; dz++) {
                    BlockPos p = new BlockPos(centerX + dx, cy + dy, centerZ + dz);
                    if (level.getBlockState(p).is(block)) {
                        return p.immutable();
                    }
                }
            }
        }
        return null;
    }

    public static BlockPos findPlacementSpotNearCenter(ServerLevel level, int cx, int cz, int prefDx, int prefDz) {
        int[][] offsets = {
                {prefDx, prefDz}, {prefDx + 1, prefDz}, {prefDx, prefDz + 1},
                {0, 0}, {2, 0}, {-2, 0}, {0, 2}, {0, -2}, {3, 1}, {-3, 1}
        };
        for (int[] off : offsets) {
            int x = cx + off[0];
            int z = cz + off[1];
            if (!level.hasChunk(x >> 4, z >> 4)) continue;
            int y = BoryaTerrain.findSafeDryGroundY(level, x, z);
            BlockPos p = new BlockPos(x, y, z);
            if (!BoryaTerrain.wet(level, p) && !BoryaTerrain.wet(level, p.below())
                    && level.getBlockState(p).canBeReplaced()
                    && BoryaTerrain.holds(level, p.below(), level.getBlockState(p.below()))) {
                return p;
            }
        }
        return null;
    }

    public static int countLogs(ChronicleBotEntity bot) {
        int total = 0;
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(ItemTags.LOGS)) total += s.getCount();
        }
        return total;
    }

    public static int countPlanks(ChronicleBotEntity bot) {
        int total = 0;
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(ItemTags.PLANKS)) total += s.getCount();
        }
        return total;
    }

    public static boolean consumePlanks(ChronicleBotEntity bot, int amount) {
        if (countPlanks(bot) < amount) return false;
        int rem = amount;
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize() && rem > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(ItemTags.PLANKS)) {
                int take = Math.min(rem, s.getCount());
                s.shrink(take);
                rem -= take;
            }
        }
        return true;
    }

    private static Item convertOneMatchingLogToPlanks(ChronicleBotEntity bot) {
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(ItemTags.LOGS)) {
                Item logItem = s.getItem();
                s.shrink(1);
                if (logItem == Items.SPRUCE_LOG) return Items.SPRUCE_PLANKS;
                if (logItem == Items.BIRCH_LOG) return Items.BIRCH_PLANKS;
                if (logItem == Items.JUNGLE_LOG) return Items.JUNGLE_PLANKS;
                if (logItem == Items.ACACIA_LOG) return Items.ACACIA_PLANKS;
                if (logItem == Items.DARK_OAK_LOG) return Items.DARK_OAK_PLANKS;
                if (logItem == Items.MANGROVE_LOG) return Items.MANGROVE_PLANKS;
                if (logItem == Items.CHERRY_LOG) return Items.CHERRY_PLANKS;
                return Items.OAK_PLANKS;
            }
        }
        return null;
    }

    public static boolean hasAnyShovel(ChronicleBotEntity bot) {
        return hasItem(bot, Items.WOODEN_SHOVEL) || hasItem(bot, Items.STONE_SHOVEL) || hasItem(bot, Items.IRON_SHOVEL);
    }

    public static boolean hasAnyPrimaryTool(ChronicleBotEntity bot) {
        return hasItem(bot, Items.WOODEN_PICKAXE) || hasItem(bot, Items.STONE_PICKAXE) || hasItem(bot, Items.IRON_PICKAXE)
                || hasItem(bot, Items.WOODEN_AXE) || hasItem(bot, Items.STONE_AXE) || hasItem(bot, Items.IRON_AXE)
                || hasItem(bot, Items.WOODEN_HOE) || hasItem(bot, Items.STONE_HOE) || hasItem(bot, Items.IRON_HOE)
                || hasItem(bot, Items.WOODEN_SWORD) || hasItem(bot, Items.STONE_SWORD) || hasItem(bot, Items.IRON_SWORD)
                || hasItem(bot, Items.MACE);
    }

    private static boolean hasStoneOrBetterPrimaryTool(ChronicleBotEntity bot, UrbanEconomyAndProfessionsEngine.ProfessionType prof) {
        return switch (prof) {
            case LUMBERJACK, BUILDER -> hasItem(bot, Items.STONE_AXE) || hasItem(bot, Items.IRON_AXE);
            case GUARD, AIRBORNE_GUARD -> hasItem(bot, Items.STONE_SWORD) || hasItem(bot, Items.IRON_SWORD) || hasItem(bot, Items.MACE);
            case FARMER -> hasItem(bot, Items.STONE_HOE) || hasItem(bot, Items.IRON_HOE);
            default -> hasItem(bot, Items.STONE_PICKAXE) || hasItem(bot, Items.IRON_PICKAXE);
        };
    }

    public static boolean hasItem(ChronicleBotEntity bot, Item item) {
        return countItem(bot, item) > 0;
    }

    public static int countItem(ChronicleBotEntity bot, Item item) {
        int total = 0;
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(item)) total += s.getCount();
        }
        return total;
    }

    public static boolean consumeItem(ChronicleBotEntity bot, Item item, int amount) {
        if (countItem(bot, item) < amount) return false;
        int rem = amount;
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize() && rem > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(item)) {
                int take = Math.min(rem, s.getCount());
                s.shrink(take);
                rem -= take;
            }
        }
        return true;
    }
}
