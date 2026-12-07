package com.yunexal.chronicles.server.building;

import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.survival.BoryaBreakingAndEscape;
import com.yunexal.chronicles.server.survival.BoryaCraftingAndStationEngine;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.ArrayList;
import java.util.List;

/**
 * Coordinates Architectural Urban Planning & Genuine Resource-Driven House Construction:
 *  - Plans non-overlapping building plots arranged along neat village streets around each settlement plaza,
 *  - Levels natural grass/dirt/sand inside the building interior & perimeter before placing walls,
 *  - Extends solid cobblestone foundation stilts down to solid earth so NO house floats on slopes,
 *  - Places real multi-block doors, colored faction beds, glazed glass windows, chests, furnaces, crafting tables,
 *    and 6-layer heraldic banners while consuming actual gathered/crafted blocks!
 *  - Registers completed houses as indoor night shelters & workstations in SettlementLedger.
 */
public final class SettlementArchitectureManager {

    public static final class SettlementBuildPlot {
        public final HouseBlueprints.BuildingType type;
        public final BlockPos origin;
        public final List<HouseBlueprints.BlockStep> steps;
        public int nextStepIdx = 0;
        public boolean sitePrepared = false;
        public boolean completed = false;

        SettlementBuildPlot(HouseBlueprints.BuildingType type, BlockPos origin) {
            this.type = type;
            this.origin = origin;
            this.steps = HouseBlueprints.getBlueprintSteps(type);
        }

        public BlockPos interiorAnchor() {
            return origin.offset(HouseBlueprints.interiorAnchorOffset(type));
        }

        public BlockPos workStandSpot() {
            int max = steps.size();
            if (nextStepIdx < max) {
                var step = steps.get(nextStepIdx);
                return origin.offset(Math.max(-2, Math.min(type.widthX + 1, step.dx())), 1, Math.max(-2, step.dz() - 1));
            }
            return origin.offset(type.widthX / 2, 1, -2);
        }
    }

    private final Int2ObjectOpenHashMap<List<SettlementBuildPlot>> plotsBySettlement = new Int2ObjectOpenHashMap<>(128);

    /**
     * Returns the current unfinished building plot for this colony, dynamically scheduling the next appropriate
     * architectural project (Workshop -> Cottage 1 -> Cottage 2 -> Smithy -> Cottage 3 -> Watchtower -> Town Hall -> ...).
     */
    public synchronized SettlementBuildPlot getOrPlanActivePlot(
            ServerLevel level,
            KingdomGeopoliticsEngine.KingdomState colony,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (colony == null || ledger == null) return null;
        List<SettlementBuildPlot> plots = plotsBySettlement.computeIfAbsent(colony.kingdomId, k -> new ArrayList<>(12));

        for (int i = 0; i < plots.size(); i++) {
            SettlementBuildPlot p = plots.get(i);
            if (!p.completed) {
                return p;
            }
        }

        int completedCount = plots.size();
        HouseBlueprints.BuildingType nextType = pickNextArchitecturalType(completedCount, colony);
        BlockPos origin = choosePlotOrigin(level, colony.capitalX, colony.capitalZ, completedCount, nextType);
        if (origin == null) {
            return null;
        }
        SettlementBuildPlot created = new SettlementBuildPlot(nextType, origin);
        plots.add(created);
        return created;
    }

    public synchronized List<SettlementBuildPlot> getPlotsForSettlement(int settlementId) {
        return plotsBySettlement.getOrDefault(settlementId, List.of());
    }

    private static HouseBlueprints.BuildingType pickNextArchitecturalType(
            int index,
            KingdomGeopoliticsEngine.KingdomState colony
    ) {
        return switch (index) {
            case 0 -> HouseBlueprints.BuildingType.WORKSHOP_PAVILION;
            case 1, 2 -> HouseBlueprints.BuildingType.PEASANT_COTTAGE;
            case 3 -> HouseBlueprints.BuildingType.BLACKSMITH_SMITHY;
            case 4 -> HouseBlueprints.BuildingType.PEASANT_COTTAGE;
            case 5 -> HouseBlueprints.BuildingType.GUARD_WATCHTOWER;
            case 6 -> (colony.populationCount >= 14) ? HouseBlueprints.BuildingType.TOWN_HALL : HouseBlueprints.BuildingType.PEASANT_COTTAGE;
            case 7 -> HouseBlueprints.BuildingType.GUARD_WATCHTOWER;
            default -> (index % 5 == 0) ? HouseBlueprints.BuildingType.TOWN_HALL
                    : (index % 4 == 3 ? HouseBlueprints.BuildingType.BLACKSMITH_SMITHY : HouseBlueprints.BuildingType.PEASANT_COTTAGE);
        };
    }

    private static BlockPos choosePlotOrigin(
            ServerLevel level,
            int capitalX,
            int capitalZ,
            int index,
            HouseBlueprints.BuildingType type
    ) {
        int[][] streetOffsets = {
                {-3, 5},    // Workshop pavilion just south of town square
                {9, 4},     // Cottage 1 east street
                {-13, 4},   // Cottage 2 west street
                {9, -9},    // Smithy northeast
                {-13, -9},  // Cottage 3 northwest
                {21, -2},   // East Watchtower perimeter
                {-5, 16},   // Town Hall Grand South Avenue
                {-23, -2},  // West Watchtower perimeter
                {20, 13},
                {-20, 13},
                {8, -21},
                {-12, -21}
        };
        int ox, oz;
        if (index < streetOffsets.length) {
            ox = capitalX + streetOffsets[index][0];
            oz = capitalZ + streetOffsets[index][1];
        } else {
            double angle = index * 2.399963229728653;
            double rad = 20.0 + (index - streetOffsets.length) * 6.5;
            ox = capitalX + (int) Math.round(Math.cos(angle) * rad) - type.widthX / 2;
            oz = capitalZ + (int) Math.round(Math.sin(angle) * rad) - type.depthZ / 2;
        }
        if (!level.hasChunk(ox >> 4, oz >> 4)) {
            return null;
        }
        int oy = BoryaTerrain.findSafeDryGroundY(level, ox + type.widthX / 2, oz + type.depthZ / 2);
        return new BlockPos(ox, oy, oz);
    }

    /**
     * Executes ONE physical construction step (site-clearing OR foundation/block placement) within realistic reach!
     * Returns true if the builder placed/cleared something this action tick, false if waiting for materials.
     */
    public boolean advancePlotConstructionStep(
            ServerLevel level,
            ChronicleBotEntity builder,
            KingdomGeopoliticsEngine.KingdomState colony,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            UrbanEconomyAndProfessionsEngine economy,
            KingdomGeopoliticsEngine geopolitics,
            SettlementBuildPlot plot
    ) {
        if (plot == null || plot.completed || ledger == null) return false;

        // Stage 1: Prepare & clear natural grass/dirt/sand/leaves inside the house interior so rooms aren't cluttered!
        if (!plot.sitePrepared) {
            BlockPos clearTarget = findNextSiteObstructionToClear(level, plot, economy);
            if (clearTarget != null) {
                BlockState bs = level.getBlockState(clearTarget);
                if (!bs.isAir() && !bs.canBeReplaced() && bs.getDestroySpeed(level, clearTarget) >= 0.0f) {
                    BoryaBreakingAndEscape.selectBestToolFor(builder, bs);
                    level.destroyBlock(clearTarget, true, builder);
                    BoryaBreakingAndEscape.collectNearbyDrops(builder, level, clearTarget, 3.0);
                    builder.swing(InteractionHand.MAIN_HAND, true);
                    return true;
                }
            }
            plot.sitePrepared = true;
        }

        // Advance past already-fulfilled identical blocks cleanly (no tick wasted!)
        while (plot.nextStepIdx < plot.steps.size()) {
            HouseBlueprints.BlockStep step = plot.steps.get(plot.nextStepIdx);
            BlockPos pos = plot.origin.offset(step.dx(), step.dy(), step.dz());

            if (isStepAlreadyBuilt(level, pos, step)) {
                plot.nextStepIdx++;
                continue;
            }

            // Ensure unobstructed target cell before placing wall/roof (clears stray leaves/sand/dirt naturally)
            BlockState existing = level.getBlockState(pos);
            if (!existing.isAir() && !existing.canBeReplaced() && !economy.isArtificialBlock(pos)) {
                if (existing.getDestroySpeed(level, pos) >= 0.0f) {
                    BoryaBreakingAndEscape.selectBestToolFor(builder, existing);
                    level.destroyBlock(pos, true, builder);
                    BoryaBreakingAndEscape.collectNearbyDrops(builder, level, pos, 3.0);
                    builder.swing(InteractionHand.MAIN_HAND, true);
                    return true;
                }
            }

            // Extend cobblestone plinth foundation down to solid rock/earth under hills so no corner hovers!
            if (step.supportBelow()) {
                for (int down = 1; down <= 4; down++) {
                    BlockPos sub = pos.below(down);
                    BlockState subState = level.getBlockState(sub);
                    if (subState.isAir() || subState.canBeReplaced() || BoryaTerrain.wet(subState)) {
                        if (consumeBuildMaterial(builder, ledger, HouseBlueprints.MaterialCostKind.COBBLESTONE)) {
                            level.setBlock(sub, Blocks.COBBLESTONE.defaultBlockState(), 3);
                            economy.markArtificialBlock(sub.getX(), sub.getY(), sub.getZ());
                            ledger.builtBlocks++;
                            builder.swing(InteractionHand.MAIN_HAND, true);
                            level.playSound(null, sub, SoundEvents.STONE_PLACE, SoundSource.BLOCKS, 0.7f, 1.0f);
                            return true;
                        }
                        return false; // Wait until cobble/timber arrives
                    }
                    break;
                }
            }

            // Consume real material & resolve block state (with smart timber/window fallback!)
            BlockState toPlace = resolveAndConsumeForStep(builder, ledger, step, colony);
            if (toPlace == null) {
                return false; // Needs more logs/planks/cobble/materials!
            }

            // Atomic placement for multi-part Doors & Beds so updateShape never breaks the first half!
            if (step.atomicDoor()) {
                BlockPos upperPos = pos.above();
                BlockState lower = toPlace;
                BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
                level.setBlock(pos, lower, 2);
                level.setBlock(upperPos, upper, 2);
                economy.markArtificialBlock(pos.getX(), pos.getY(), pos.getZ());
                economy.markArtificialBlock(upperPos.getX(), upperPos.getY(), upperPos.getZ());
                level.playSound(null, pos, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 0.8f, 1.0f);
            } else if (step.atomicBed()) {
                BlockPos headPos = pos.relative(step.facingDir());
                Block bedBlock = bedBlockForColor(colony.primaryColor);
                BlockState foot = bedBlock.defaultBlockState()
                        .setValue(BedBlock.FACING, step.facingDir())
                        .setValue(BedBlock.PART, BedPart.FOOT);
                BlockState head = bedBlock.defaultBlockState()
                        .setValue(BedBlock.FACING, step.facingDir())
                        .setValue(BedBlock.PART, BedPart.HEAD);
                level.setBlock(pos, foot, 2);
                level.setBlock(headPos, head, 2);
                economy.markArtificialBlock(pos.getX(), pos.getY(), pos.getZ());
                economy.markArtificialBlock(headPos.getX(), headPos.getY(), headPos.getZ());
                level.playSound(null, pos, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 0.8f, 1.0f);
            } else if (step.costKind() == HouseBlueprints.MaterialCostKind.BANNER) {
                BlockState bannerState = resolveBannerState(step.primaryState(), colony.primaryColor);
                level.setBlock(pos, bannerState, 3);
                economy.markArtificialBlock(pos.getX(), pos.getY(), pos.getZ());
                BlockEntity be = level.getBlockEntity(pos);
                if (be instanceof BannerBlockEntity bannerBe && geopolitics != null) {
                    bannerBe.setPatterns(geopolitics.buildBannerLayers(level.registryAccess(), colony));
                    bannerBe.setChanged();
                }
                level.playSound(null, pos, SoundEvents.WOOL_PLACE, SoundSource.BLOCKS, 0.8f, 1.0f);
            } else {
                level.setBlock(pos, toPlace, 3);
                economy.markArtificialBlock(pos.getX(), pos.getY(), pos.getZ());
                registerPlacedWorkstation(pos, toPlace, ledger);
                level.playSound(null, pos,
                        step.costKind() == HouseBlueprints.MaterialCostKind.COBBLESTONE
                                ? SoundEvents.STONE_PLACE : SoundEvents.WOOD_PLACE,
                        SoundSource.BLOCKS, 0.65f, 1.0f);
            }

            ledger.builtBlocks++;
            plot.nextStepIdx++;
            builder.swing(InteractionHand.MAIN_HAND, true);
            if (plot.nextStepIdx >= plot.steps.size()) {
                onPlotCompleted(plot, ledger);
            }
            return true;
        }

        onPlotCompleted(plot, ledger);
        return false;
    }

    private static void onPlotCompleted(
            SettlementBuildPlot plot,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (plot.completed) return;
        plot.completed = true;
        ledger.bedCapacity = Math.min(180, ledger.bedCapacity + plot.type.bedBonus);
        BlockPos anchor = plot.interiorAnchor();
        if (!ledger.shelterHomes.contains(anchor)) {
            ledger.shelterHomes.add(anchor.immutable());
        }
    }

    private static void registerPlacedWorkstation(
            BlockPos pos,
            BlockState state,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (state.is(Blocks.CRAFTING_TABLE)) {
            ledger.hasCraftingTable = true;
            if (ledger.craftingTablePos == null) ledger.craftingTablePos = pos.immutable();
        } else if (state.is(Blocks.FURNACE)) {
            ledger.hasFurnace = true;
            BlockPos im = pos.immutable();
            if (!ledger.furnacePositions.contains(im)) ledger.furnacePositions.add(im);
        } else if (state.is(Blocks.CHEST)) {
            ledger.hasStorageChest = true;
            BlockPos im = pos.immutable();
            if (!ledger.chestPositions.contains(im)) ledger.chestPositions.add(im);
        }
    }

    private static boolean isStepAlreadyBuilt(
            ServerLevel level,
            BlockPos pos,
            HouseBlueprints.BlockStep step
    ) {
        BlockState current = level.getBlockState(pos);
        if (step.atomicDoor()) {
            return current.getBlock() instanceof DoorBlock;
        }
        if (step.atomicBed()) {
            return current.getBlock() instanceof BedBlock;
        }
        return current.is(step.primaryState().getBlock());
    }

    private static BlockPos findNextSiteObstructionToClear(
            ServerLevel level,
            SettlementBuildPlot plot,
            UrbanEconomyAndProfessionsEngine economy
    ) {
        int maxClearY = Math.min(4, plot.type.heightY - 1);
        for (int dy = 1; dy <= maxClearY; dy++) {
            for (int dx = 0; dx < plot.type.widthX; dx++) {
                for (int dz = 0; dz < plot.type.depthZ; dz++) {
                    BlockPos p = plot.origin.offset(dx, dy, dz);
                    if (economy.isArtificialBlock(p)) continue;
                    BlockState s = level.getBlockState(p);
                    if (!s.isAir() && !s.canBeReplaced()) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private static BlockState resolveAndConsumeForStep(
            ChronicleBotEntity bot,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            HouseBlueprints.BlockStep step,
            KingdomGeopoliticsEngine.KingdomState colony
    ) {
        if (step.costKind() == HouseBlueprints.MaterialCostKind.GLASS_OR_FENCE) {
            if (consumeBuildMaterial(bot, ledger, HouseBlueprints.MaterialCostKind.GLASS_OR_FENCE)) {
                return step.primaryState(); // Real Glass Pane!
            }
            // If no glass smelted yet, gracefully build authentic Oak Fence window grille from timber!
            if (consumeBuildMaterial(bot, ledger, HouseBlueprints.MaterialCostKind.PLANKS)) {
                return Blocks.OAK_FENCE.defaultBlockState();
            }
            return null;
        }
        if (consumeBuildMaterial(bot, ledger, step.costKind())) {
            return step.primaryState();
        }
        // Cobble early pioneer fallback: allow oak log frame before quarry depth is hit
        if (step.costKind() == HouseBlueprints.MaterialCostKind.COBBLESTONE
                && step.dy() == 0
                && consumeBuildMaterial(bot, ledger, HouseBlueprints.MaterialCostKind.OAK_LOG)) {
            return Blocks.OAK_LOG.defaultBlockState();
        }
        return null;
    }

    private static boolean consumeBuildMaterial(
            ChronicleBotEntity bot,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            HouseBlueprints.MaterialCostKind kind
    ) {
        return switch (kind) {
            case NONE, BANNER -> true;
            case COBBLESTONE -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.COBBLESTONE, 1)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE]--;
                    yield true;
                }
                yield false;
            }
            case OAK_LOG -> {
                if (consumeOneLogFromBot(bot)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
                    yield true;
                }
                yield false;
            }
            case PLANKS -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.SPRUCE_STAIRS, 1)
                        || BoryaCraftingAndStationEngine.consumeItem(bot, Items.SPRUCE_SLAB, 1)
                        || BoryaCraftingAndStationEngine.consumePlanks(bot, 1)) {
                    yield true;
                }
                if (consumeOneLogFromBot(bot)) {
                    bot.getInventory().add(new ItemStack(Items.OAK_PLANKS, 3));
                    yield true;
                }
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
                    bot.getInventory().add(new ItemStack(Items.OAK_PLANKS, 3));
                    yield true;
                }
                yield false;
            }
            case GLASS_OR_FENCE -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.GLASS_PANE, 1)) yield true;
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.GLASS, 1)) {
                    bot.getInventory().add(new ItemStack(Items.GLASS_PANE, 2));
                    yield true;
                }
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_GLASS] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_GLASS]--;
                    yield true;
                }
                yield false;
            }
            case DOOR -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.OAK_DOOR, 1)) yield true;
                if (BoryaCraftingAndStationEngine.consumePlanks(bot, 2)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
                    yield true;
                }
                yield false;
            }
            case CHEST -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.CHEST, 1)) yield true;
                if (BoryaCraftingAndStationEngine.consumePlanks(bot, 6)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] >= 2) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] -= 2;
                    yield true;
                }
                yield false;
            }
            case FURNACE -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.FURNACE, 1)) yield true;
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.COBBLESTONE, 8)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] >= 8) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] -= 8;
                    yield true;
                }
                yield false;
            }
            case CRAFTING_TABLE -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.CRAFTING_TABLE, 1)) yield true;
                if (BoryaCraftingAndStationEngine.consumePlanks(bot, 4)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] >= 1) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] -= 1;
                    yield true;
                }
                yield false;
            }
            case TORCH_OR_LANTERN -> {
                if (BoryaCraftingAndStationEngine.consumeItem(bot, Items.LANTERN, 1)
                        || BoryaCraftingAndStationEngine.consumeItem(bot, Items.TORCH, 1)) {
                    yield true;
                }
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL]--;
                    yield true;
                }
                yield true; // Frontier rushlight/campfire torch from workshop embers when logs built
            }
            case LADDER -> {
                if (BoryaCraftingAndStationEngine.consumePlanks(bot, 1)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] > 0) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
                    yield true;
                }
                yield false;
            }
            case BED -> {
                if (BoryaCraftingAndStationEngine.consumePlanks(bot, 3)) yield true;
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] >= 1) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG]--;
                    yield true;
                }
                yield false;
            }
        };
    }

    private static boolean consumeOneLogFromBot(ChronicleBotEntity bot) {
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(net.minecraft.tags.ItemTags.LOGS)) {
                s.shrink(1);
                return true;
            }
        }
        return false;
    }

    private static Block bedBlockForColor(DyeColor color) {
        return switch (color) {
            case WHITE -> Blocks.WHITE_BED;
            case ORANGE -> Blocks.ORANGE_BED;
            case MAGENTA -> Blocks.MAGENTA_BED;
            case LIGHT_BLUE -> Blocks.LIGHT_BLUE_BED;
            case YELLOW -> Blocks.YELLOW_BED;
            case LIME -> Blocks.LIME_BED;
            case PINK -> Blocks.PINK_BED;
            case GRAY -> Blocks.GRAY_BED;
            case LIGHT_GRAY -> Blocks.LIGHT_GRAY_BED;
            case CYAN -> Blocks.CYAN_BED;
            case PURPLE -> Blocks.PURPLE_BED;
            case BLUE -> Blocks.BLUE_BED;
            case BROWN -> Blocks.BROWN_BED;
            case GREEN -> Blocks.GREEN_BED;
            case BLACK -> Blocks.BLACK_BED;
            default -> Blocks.RED_BED;
        };
    }

    private static BlockState resolveBannerState(BlockState template, DyeColor color) {
        if (template.getBlock() instanceof WallBannerBlock) {
            Direction facing = template.getValue(WallBannerBlock.FACING);
            Block wb = switch (color) {
                case WHITE -> Blocks.WHITE_WALL_BANNER;
                case ORANGE -> Blocks.ORANGE_WALL_BANNER;
                case MAGENTA -> Blocks.MAGENTA_WALL_BANNER;
                case LIGHT_BLUE -> Blocks.LIGHT_BLUE_WALL_BANNER;
                case YELLOW -> Blocks.YELLOW_WALL_BANNER;
                case LIME -> Blocks.LIME_WALL_BANNER;
                case PINK -> Blocks.PINK_WALL_BANNER;
                case GRAY -> Blocks.GRAY_WALL_BANNER;
                case LIGHT_GRAY -> Blocks.LIGHT_GRAY_WALL_BANNER;
                case CYAN -> Blocks.CYAN_WALL_BANNER;
                case PURPLE -> Blocks.PURPLE_WALL_BANNER;
                case BLUE -> Blocks.BLUE_WALL_BANNER;
                case BROWN -> Blocks.BROWN_WALL_BANNER;
                case GREEN -> Blocks.GREEN_WALL_BANNER;
                case BLACK -> Blocks.BLACK_WALL_BANNER;
                default -> Blocks.RED_WALL_BANNER;
            };
            return wb.defaultBlockState().setValue(WallBannerBlock.FACING, facing);
        }
        return BannerBlock.byColor(color).defaultBlockState();
    }
}
