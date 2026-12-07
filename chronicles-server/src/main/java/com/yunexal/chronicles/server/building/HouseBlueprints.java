package com.yunexal.chronicles.server.building;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Curated Architectural Blueprints for Yunexal Chronicles Settlements:
 *  - WORKSHOP_PAVILION (7x7x7): Town starter workshop with cobblestone plinth, timber posts, pitched spruce roof,
 *    lantern porch, hinged oak door, Crafting Table, Furnace, Chest, Wall Torches, and glass windows.
 *  - PEASANT_COTTAGE (7x7x7): Cozy timber-and-stone family house with leveled plinth, stone chimney, glazed windows,
 *    pitched A-frame roof, interior floor, colored Bed, Chest, Torches, and sheltered interior space.
 *  - BLACKSMITH_SMITHY (8x7x7): Stone forge with twin Furnaces, tall chimney stack, iron bar forge window, & chest.
 *  - GUARD_WATCHTOWER (5x5x10): Stone-and-timber lookout tower with interior ladders, battlements, torches & Banner.
 *  - TOWN_HALL (11x9x9): Royal Kingdom Hall with raised entrance steps, double doors, glazed windows & Faction Banners.
 */
public final class HouseBlueprints {

    public enum BuildingType {
        WORKSHOP_PAVILION("Майстерня колонії", 7, 7, 7, 4),
        PEASANT_COTTAGE("Затишна хата", 7, 7, 7, 4),
        BLACKSMITH_SMITHY("Кузня і горно", 8, 7, 7, 2),
        GUARD_WATCHTOWER("Сторожова вежа", 5, 5, 10, 2),
        TOWN_HALL("Ратуша держави", 11, 9, 9, 8);

        public final String displayNameUk;
        public final int widthX;
        public final int depthZ;
        public final int heightY;
        public final int bedBonus;

        BuildingType(String displayNameUk, int widthX, int depthZ, int heightY, int bedBonus) {
            this.displayNameUk = displayNameUk;
            this.widthX = widthX;
            this.depthZ = depthZ;
            this.heightY = heightY;
            this.bedBonus = bedBonus;
        }
    }

    public enum MaterialCostKind {
        NONE,
        COBBLESTONE,
        OAK_LOG,
        PLANKS,
        GLASS_OR_FENCE,
        DOOR,
        CHEST,
        FURNACE,
        CRAFTING_TABLE,
        TORCH_OR_LANTERN,
        LADDER,
        BED,
        BANNER
    }

    public record BlockStep(
            int dx,
            int dy,
            int dz,
            BlockState primaryState,
            MaterialCostKind costKind,
            boolean supportBelow,
            boolean atomicDoor,
            boolean atomicBed,
            Direction facingDir
    ) {
        static BlockStep block(int dx, int dy, int dz, BlockState state, MaterialCostKind cost) {
            return new BlockStep(dx, dy, dz, state, cost, dy == 0, false, false, Direction.NORTH);
        }

        static BlockStep blockNoPlinth(int dx, int dy, int dz, BlockState state, MaterialCostKind cost) {
            return new BlockStep(dx, dy, dz, state, cost, false, false, false, Direction.NORTH);
        }

        static BlockStep door(int dx, int dy, int dz, Direction facing) {
            return new BlockStep(dx, dy, dz,
                    Blocks.OAK_DOOR.defaultBlockState()
                            .setValue(DoorBlock.FACING, facing)
                            .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER),
                    MaterialCostKind.DOOR, false, true, false, facing);
        }

        static BlockStep bed(int dx, int dy, int dz, Direction headFacing, DyeColor color) {
            return new BlockStep(dx, dy, dz,
                    Blocks.RED_BED.defaultBlockState()
                            .setValue(BedBlock.FACING, headFacing)
                            .setValue(BedBlock.PART, BedPart.FOOT),
                    MaterialCostKind.BED, false, false, true, headFacing);
        }
    }

    private HouseBlueprints() {
    }

    public static BlockPos interiorAnchorOffset(BuildingType type) {
        return switch (type) {
            case WORKSHOP_PAVILION, PEASANT_COTTAGE -> new BlockPos(3, 1, 3);
            case BLACKSMITH_SMITHY -> new BlockPos(4, 1, 3);
            case GUARD_WATCHTOWER -> new BlockPos(2, 1, 2);
            case TOWN_HALL -> new BlockPos(5, 1, 4);
        };
    }

    public static List<BlockStep> getBlueprintSteps(BuildingType type) {
        return switch (type) {
            case WORKSHOP_PAVILION -> buildWorkshopPavilion();
            case PEASANT_COTTAGE -> buildPeasantCottage();
            case BLACKSMITH_SMITHY -> buildBlacksmithSmithy();
            case GUARD_WATCHTOWER -> buildGuardWatchtower();
            case TOWN_HALL -> buildTownHall();
        };
    }

    private static List<BlockStep> buildWorkshopPavilion() {
        List<BlockStep> steps = new ArrayList<>(220);

        // Floor, cobblestone perimeter foundation, oak corner posts, stone porch step (y = 0)
        for (int dx = 0; dx <= 6; dx++) {
            for (int dz = 0; dz <= 6; dz++) {
                boolean border = (dx == 0 || dx == 6 || dz == 0 || dz == 6);
                boolean corner = (dx == 0 || dx == 6) && (dz == 0 || dz == 6);
                if (corner) {
                    steps.add(BlockStep.block(dx, 0, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
                } else if (border) {
                    steps.add(BlockStep.block(dx, 0, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                } else {
                    steps.add(BlockStep.block(dx, 0, dz, Blocks.OAK_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                }
            }
        }
        steps.add(BlockStep.block(3, 0, -1,
                Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                MaterialCostKind.COBBLESTONE));

        // Lower & upper timber-frame walls + Oak Door + Glass Windows (y = 1..2)
        addFourWallShell(steps, 7, 7, 1, 2, true, true, false);
        steps.add(BlockStep.door(3, 1, 0, Direction.SOUTH));

        // Top timber wall-plate beams at y = 3 + Gable ends + Overhanging A-Frame Spruce Roof (y = 3..6)
        addPitchedGableRoofAndBeams(steps, 7, 7, 3, true);

        // Porch lantern + interior workstations (Crafting Table, Furnace, Chest, Wall Torches)
        steps.add(BlockStep.blockNoPlinth(3, 3, -1, Blocks.LANTERN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true), MaterialCostKind.TORCH_OR_LANTERN));
        steps.add(BlockStep.blockNoPlinth(1, 1, 5, Blocks.CRAFTING_TABLE.defaultBlockState(), MaterialCostKind.CRAFTING_TABLE));
        steps.add(BlockStep.blockNoPlinth(2, 1, 5, Blocks.FURNACE.defaultBlockState()
                .setValue(FurnaceBlock.FACING, Direction.NORTH), MaterialCostKind.FURNACE));
        steps.add(BlockStep.blockNoPlinth(4, 1, 5, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));
        steps.add(BlockStep.blockNoPlinth(5, 1, 5, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));
        steps.add(BlockStep.blockNoPlinth(1, 2, 1, Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.EAST), MaterialCostKind.TORCH_OR_LANTERN));
        steps.add(BlockStep.blockNoPlinth(5, 2, 1, Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.WEST), MaterialCostKind.TORCH_OR_LANTERN));

        return sortBottomUp(steps);
    }

    private static List<BlockStep> buildPeasantCottage() {
        List<BlockStep> steps = new ArrayList<>(240);

        // Floor + Cobblestone Plinth + Chimney Foundation + Oak Corner Posts (y = 0)
        for (int dx = 0; dx <= 6; dx++) {
            for (int dz = 0; dz <= 6; dz++) {
                boolean border = (dx == 0 || dx == 6 || dz == 0 || dz == 6);
                boolean corner = (dx == 0 || dx == 6) && (dz == 0 || dz == 6);
                if (corner) {
                    steps.add(BlockStep.block(dx, 0, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
                } else if (border) {
                    steps.add(BlockStep.block(dx, 0, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                } else {
                    steps.add(BlockStep.block(dx, 0, dz, Blocks.SPRUCE_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                }
            }
        }
        // Porch step + West-wall Stone Chimney hearth base
        steps.add(BlockStep.block(3, 0, -1,
                Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                MaterialCostKind.PLANKS));
        steps.add(BlockStep.block(-1, 0, 3, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));

        // Cozy cobble bottom wall course + warm plank upper walls + windows + oak door (y = 1..2)
        addFourWallShell(steps, 7, 7, 1, 2, true, false, true);
        steps.add(BlockStep.door(3, 1, 0, Direction.SOUTH));

        // Stone Chimney rising along outer West wall (-1, y=1..7, dz=3)
        for (int y = 1; y <= 6; y++) {
            steps.add(BlockStep.blockNoPlinth(-1, y, 3, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
        }
        steps.add(BlockStep.blockNoPlinth(-1, 7, 3, Blocks.COBBLESTONE_WALL.defaultBlockState(), MaterialCostKind.COBBLESTONE));

        // Pitched Gable Roof with overhang eaves (y = 3..6)
        addPitchedGableRoofAndBeams(steps, 7, 7, 3, true);

        // Interior Cozy Furniture: Faction Bed, Chest, Crafting Table, Torches, Front Lantern
        steps.add(BlockStep.blockNoPlinth(3, 3, -1, Blocks.LANTERN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true), MaterialCostKind.TORCH_OR_LANTERN));
        steps.add(BlockStep.bed(5, 1, 4, Direction.SOUTH, DyeColor.RED));
        steps.add(BlockStep.blockNoPlinth(1, 1, 5, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));
        steps.add(BlockStep.blockNoPlinth(1, 1, 3, Blocks.FURNACE.defaultBlockState()
                .setValue(FurnaceBlock.FACING, Direction.EAST), MaterialCostKind.FURNACE));
        steps.add(BlockStep.blockNoPlinth(2, 1, 5, Blocks.CRAFTING_TABLE.defaultBlockState(), MaterialCostKind.CRAFTING_TABLE));
        steps.add(BlockStep.blockNoPlinth(3, 2, 5, Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.NORTH), MaterialCostKind.TORCH_OR_LANTERN));
        steps.add(BlockStep.blockNoPlinth(1, 2, 1, Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.EAST), MaterialCostKind.TORCH_OR_LANTERN));

        return sortBottomUp(steps);
    }

    private static List<BlockStep> buildBlacksmithSmithy() {
        List<BlockStep> steps = new ArrayList<>(260);
        int w = 8, d = 7;

        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < d; dz++) {
                boolean border = (dx == 0 || dx == w - 1 || dz == 0 || dz == d - 1);
                boolean corner = (dx == 0 || dx == w - 1) && (dz == 0 || dz == d - 1);
                BlockState s = corner ? Blocks.OAK_LOG.defaultBlockState()
                        : (border || dx <= 2 ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState());
                MaterialCostKind c = corner ? MaterialCostKind.OAK_LOG : (border || dx <= 2 ? MaterialCostKind.COBBLESTONE : MaterialCostKind.PLANKS);
                steps.add(BlockStep.block(dx, 0, dz, s, c));
            }
        }
        steps.add(BlockStep.block(4, 0, -1, Blocks.COBBLESTONE_SLAB.defaultBlockState(), MaterialCostKind.COBBLESTONE));

        // Stone-heavy walls on forge side + timber on workshop side
        for (int y = 1; y <= 2; y++) {
            for (int dx = 0; dx < w; dx++) {
                for (int dz = 0; dz < d; dz++) {
                    boolean border = (dx == 0 || dx == w - 1 || dz == 0 || dz == d - 1);
                    if (!border) continue;
                    if (dz == 0 && dx == 4) continue; // Doorway
                    boolean corner = (dx == 0 || dx == w - 1) && (dz == 0 || dz == d - 1);
                    if (corner) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
                    } else if (dx >= 5 && dz == d - 1 && dx <= 6 && y == 2) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.GLASS_PANE.defaultBlockState(), MaterialCostKind.GLASS_OR_FENCE));
                    } else if (dx <= 2 || y == 1) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                    } else {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                    }
                }
            }
        }
        steps.add(BlockStep.door(4, 1, 0, Direction.SOUTH));
        addPitchedGableRoofAndBeams(steps, w, d, 3, true);

        // Tall blacksmith forge chimney over twin furnaces at (1,1,5) & (2,1,5)
        steps.add(BlockStep.blockNoPlinth(1, 1, 5, Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.FACING, Direction.NORTH), MaterialCostKind.FURNACE));
        steps.add(BlockStep.blockNoPlinth(2, 1, 5, Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.FACING, Direction.NORTH), MaterialCostKind.FURNACE));
        for (int y = 2; y <= 7; y++) {
            steps.add(BlockStep.blockNoPlinth(1, y, 6, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
            steps.add(BlockStep.blockNoPlinth(2, y, 6, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
        }
        steps.add(BlockStep.blockNoPlinth(6, 1, 5, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));
        steps.add(BlockStep.blockNoPlinth(5, 1, 5, Blocks.CRAFTING_TABLE.defaultBlockState(), MaterialCostKind.CRAFTING_TABLE));
        steps.add(BlockStep.blockNoPlinth(4, 3, -1, Blocks.LANTERN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true), MaterialCostKind.TORCH_OR_LANTERN));
        steps.add(BlockStep.blockNoPlinth(6, 2, 1, Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.WEST), MaterialCostKind.TORCH_OR_LANTERN));

        return sortBottomUp(steps);
    }

    private static List<BlockStep> buildGuardWatchtower() {
        List<BlockStep> steps = new ArrayList<>(190);
        // 5x5 tower shaft y=0..6, overhanging battlement platform y=7..8, torches & banner y=8..9
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                steps.add(BlockStep.block(dx, 0, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
            }
        }
        for (int y = 1; y <= 6; y++) {
            for (int dx = 0; dx < 5; dx++) {
                for (int dz = 0; dz < 5; dz++) {
                    boolean border = (dx == 0 || dx == 4 || dz == 0 || dz == 4);
                    boolean corner = (dx == 0 || dx == 4) && (dz == 0 || dz == 4);
                    if (!border) {
                        if (y == 6 && !(dx == 1 && dz == 3)) {
                            steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                        }
                        continue;
                    }
                    if (dz == 0 && dx == 2 && (y == 1 || y == 2)) continue;
                    // Arrow slit openings on middle floors
                    if (y == 4 && (dx == 2 || dz == 2)) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_FENCE.defaultBlockState(), MaterialCostKind.PLANKS));
                        continue;
                    }
                    if (corner) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
                    } else if (y <= 2) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                    } else {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                    }
                }
            }
        }
        steps.add(BlockStep.door(2, 1, 0, Direction.SOUTH));
        for (int y = 1; y <= 6; y++) {
            steps.add(BlockStep.blockNoPlinth(1, y, 3, Blocks.LADDER.defaultBlockState()
                    .setValue(LadderBlock.FACING, Direction.NORTH), MaterialCostKind.LADDER));
        }

        // Flared battlement floor (y=7) & crenellations (y=8)
        for (int dx = -1; dx <= 5; dx++) {
            for (int dz = -1; dz <= 5; dz++) {
                boolean rim = (dx == -1 || dx == 5 || dz == -1 || dz == 5);
                if (rim) {
                    steps.add(BlockStep.blockNoPlinth(dx, 7, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                    if ((dx + dz) % 2 == 0) {
                        steps.add(BlockStep.blockNoPlinth(dx, 8, dz, Blocks.COBBLESTONE_WALL.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                    } else {
                        steps.add(BlockStep.blockNoPlinth(dx, 8, dz, Blocks.TORCH.defaultBlockState(), MaterialCostKind.TORCH_OR_LANTERN));
                    }
                }
            }
        }
        steps.add(BlockStep.blockNoPlinth(2, 7, -1, Blocks.RED_BANNER.defaultBlockState(), MaterialCostKind.BANNER));
        steps.add(BlockStep.blockNoPlinth(3, 1, 3, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));

        return sortBottomUp(steps);
    }

    private static List<BlockStep> buildTownHall() {
        List<BlockStep> steps = new ArrayList<>(420);
        int w = 11, d = 9;

        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < d; dz++) {
                boolean border = (dx == 0 || dx == w - 1 || dz == 0 || dz == d - 1);
                boolean pillar = ((dx == 0 || dx == w - 1 || dx == 3 || dx == 7) && (dz == 0 || dz == d - 1))
                        || ((dx == 0 || dx == w - 1) && dz == 4);
                BlockState s = pillar ? Blocks.OAK_LOG.defaultBlockState()
                        : (border ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState());
                MaterialCostKind c = pillar ? MaterialCostKind.OAK_LOG : (border ? MaterialCostKind.COBBLESTONE : MaterialCostKind.PLANKS);
                steps.add(BlockStep.block(dx, 0, dz, s, c));
            }
        }
        // Grand front stairs
        steps.add(BlockStep.block(4, 0, -1, Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.SOUTH), MaterialCostKind.COBBLESTONE));
        steps.add(BlockStep.block(5, 0, -1, Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.SOUTH), MaterialCostKind.COBBLESTONE));
        steps.add(BlockStep.block(6, 0, -1, Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.SOUTH), MaterialCostKind.COBBLESTONE));

        // Walls (y = 1..3) with double doorway at dx=5..6, dz=0 and wide glazed windows!
        for (int y = 1; y <= 3; y++) {
            for (int dx = 0; dx < w; dx++) {
                for (int dz = 0; dz < d; dz++) {
                    boolean border = (dx == 0 || dx == w - 1 || dz == 0 || dz == d - 1);
                    if (!border) continue;
                    if (dz == 0 && (dx == 5 || dx == 4) && y <= 2) continue;
                    boolean pillar = ((dx == 0 || dx == w - 1 || dx == 3 || dx == 7) && (dz == 0 || dz == d - 1))
                            || ((dx == 0 || dx == w - 1) && dz == 4);
                    boolean window = (y == 2) && (
                            ((dz == 0 || dz == d - 1) && (dx == 1 || dx == 2 || dx == 8 || dx == 9))
                                    || ((dx == 0 || dx == w - 1) && (dz == 2 || dz == 6))
                    );
                    if (pillar) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
                    } else if (window) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.GLASS_PANE.defaultBlockState(), MaterialCostKind.GLASS_OR_FENCE));
                    } else if (y == 1) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                    } else {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                    }
                }
            }
        }
        steps.add(BlockStep.door(4, 1, 0, Direction.SOUTH));
        steps.add(BlockStep.door(5, 1, 0, Direction.SOUTH));

        addPitchedGableRoofAndBeams(steps, w, d, 4, false);

        // Heraldic Faction Banners flanking entrance & council chest
        steps.add(BlockStep.blockNoPlinth(3, 2, -1, Blocks.RED_WALL_BANNER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.WallBannerBlock.FACING, Direction.NORTH), MaterialCostKind.BANNER));
        steps.add(BlockStep.blockNoPlinth(7, 2, -1, Blocks.RED_WALL_BANNER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.WallBannerBlock.FACING, Direction.NORTH), MaterialCostKind.BANNER));
        steps.add(BlockStep.blockNoPlinth(5, 1, 7, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));
        steps.add(BlockStep.blockNoPlinth(4, 1, 7, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH), MaterialCostKind.CHEST));
        steps.add(BlockStep.blockNoPlinth(6, 1, 7, Blocks.CRAFTING_TABLE.defaultBlockState(), MaterialCostKind.CRAFTING_TABLE));
        steps.add(BlockStep.blockNoPlinth(5, 4, -1, Blocks.LANTERN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true), MaterialCostKind.TORCH_OR_LANTERN));

        return sortBottomUp(steps);
    }

    private static void addFourWallShell(
            List<BlockStep> steps,
            int w,
            int d,
            int minY,
            int maxY,
            boolean frontDoorCenter,
            boolean fullTimberLower,
            boolean stoneBaseCourse
    ) {
        int doorDx = w / 2;
        for (int y = minY; y <= maxY; y++) {
            for (int dx = 0; dx < w; dx++) {
                for (int dz = 0; dz < d; dz++) {
                    boolean border = (dx == 0 || dx == w - 1 || dz == 0 || dz == d - 1);
                    if (!border) continue;
                    if (frontDoorCenter && dz == 0 && dx == doorDx) continue;
                    boolean corner = (dx == 0 || dx == w - 1) && (dz == 0 || dz == d - 1);
                    boolean window = (y == 2) && (
                            ((dz == 0) && (dx == 1 || dx == w - 2))
                                    || ((dz == d - 1) && (dx >= 2 && dx <= w - 3))
                                    || ((dx == 0 || dx == w - 1) && (dz >= 2 && dz <= d - 3))
                    );

                    if (corner) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
                    } else if (window) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.GLASS_PANE.defaultBlockState(), MaterialCostKind.GLASS_OR_FENCE));
                    } else if (stoneBaseCourse && y == 1 && !fullTimberLower) {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.COBBLESTONE.defaultBlockState(), MaterialCostKind.COBBLESTONE));
                    } else {
                        steps.add(BlockStep.blockNoPlinth(dx, y, dz, Blocks.OAK_PLANKS.defaultBlockState(), MaterialCostKind.PLANKS));
                    }
                }
            }
        }
    }

    /**
     * Builds a watertight, overhanging pitched A-Frame Spruce Roof over any rectangular wall box [0..w-1] x [0..d-1]
     * starting with top plate beams at `wallTopY`.
     */
    private static void addPitchedGableRoofAndBeams(List<BlockStep> steps, int w, int d, int wallTopY, boolean atticWindow) {
        // Horizontal Oak Log top plate beam around perimeter & plank gable infill at wallTopY
        for (int dx = 0; dx < w; dx++) {
            steps.add(BlockStep.blockNoPlinth(dx, wallTopY, 0, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
            steps.add(BlockStep.blockNoPlinth(dx, wallTopY, d - 1, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
        }
        for (int dz = 1; dz < d - 1; dz++) {
            steps.add(BlockStep.blockNoPlinth(0, wallTopY, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
            steps.add(BlockStep.blockNoPlinth(w - 1, wallTopY, dz, Blocks.OAK_LOG.defaultBlockState(), MaterialCostKind.OAK_LOG));
        }

        // Eave overhang stairs outside walls at y = wallTopY
        for (int dz = -1; dz <= d; dz++) {
            steps.add(BlockStep.blockNoPlinth(-1, wallTopY, dz,
                    Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST).setValue(StairBlock.HALF, Half.BOTTOM),
                    MaterialCostKind.PLANKS));
            steps.add(BlockStep.blockNoPlinth(w, wallTopY, dz,
                    Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST).setValue(StairBlock.HALF, Half.BOTTOM),
                    MaterialCostKind.PLANKS));
        }

        // Step stairs symmetrically inward up to ridge crest
        int halfSpan = w / 2;
        for (int layer = 0; layer < halfSpan; layer++) {
            int y = wallTopY + 1 + layer;
            int leftX = layer;
            int rightX = (w - 1) - layer;

            for (int dz = -1; dz <= d; dz++) {
                if (leftX < rightX) {
                    steps.add(BlockStep.blockNoPlinth(leftX, y, dz,
                            Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST),
                            MaterialCostKind.PLANKS));
                    steps.add(BlockStep.blockNoPlinth(rightX, y, dz,
                            Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST),
                            MaterialCostKind.PLANKS));
                } else {
                    // Single center column ridge block
                    steps.add(BlockStep.blockNoPlinth(leftX, y, dz,
                            Blocks.SPRUCE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                            MaterialCostKind.PLANKS));
                }
            }

            // Fill solid triangular plank gable wall inside dz = 0 and dz = d - 1 between stairs!
            for (int gx = leftX + 1; gx <= rightX - 1; gx++) {
                boolean atticPane = atticWindow && layer == 0 && gx == w / 2;
                BlockState gableBlock = atticPane ? Blocks.GLASS_PANE.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState();
                MaterialCostKind cost = atticPane ? MaterialCostKind.GLASS_OR_FENCE : MaterialCostKind.PLANKS;
                steps.add(BlockStep.blockNoPlinth(gx, y, 0, gableBlock, cost));
                steps.add(BlockStep.blockNoPlinth(gx, y, d - 1, gableBlock, cost));
            }
        }

        // Ridge slab crest for even-width buildings (e.g. w=8 Blacksmith) so no split open gap remains
        if (w % 2 == 0) {
            int topY = wallTopY + 1 + halfSpan;
            for (int dz = -1; dz <= d; dz++) {
                steps.add(BlockStep.blockNoPlinth(halfSpan - 1, topY - 1, dz, Blocks.SPRUCE_SLAB.defaultBlockState()
                        .setValue(SlabBlock.TYPE, SlabType.TOP), MaterialCostKind.PLANKS));
                steps.add(BlockStep.blockNoPlinth(halfSpan, topY - 1, dz, Blocks.SPRUCE_SLAB.defaultBlockState()
                        .setValue(SlabBlock.TYPE, SlabType.TOP), MaterialCostKind.PLANKS));
            }
        }
    }

    private static List<BlockStep> sortBottomUp(List<BlockStep> raw) {
        raw.sort(Comparator
                .comparingInt(BlockStep::dy)
                .thenComparingInt(BlockStep::dz)
                .thenComparingInt(BlockStep::dx));
        return List.copyOf(raw);
    }
}
