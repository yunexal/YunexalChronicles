# YunexalChronicles

Autonomous up-to-20,000-citizen Data-Oriented Living Continent simulation for Purpur `1.21.4` and Velocity on **Yunexal Network**, requiring **zero client mods** and **zero runtime LLMs**.

## Key Architecture
- **3-Tier LOD Simulation**: Up to 80 materialized vanilla `ServerPlayer` NMS citizens around players (Tier 0), tactical regional SoA agents (Tier 1), and cache-linear 20k macro continent sweeps (Tier 2).
- **Baritone-Analog Movement & Survival Engine**: Off-thread virtual-thread 3D Voxel A* routing over `LockFreeChunkSnapshot`, parabolic jump corridors, Borya-style sand/crater self-rescue, full-tree bottom-to-top felling + replanting, and stepped staircase mining.
- **Physical Economy & Architectural Housing**: Genuine 2x2 / 3x3 Crafting Table progression, smelting (`RAW_IRON -> IRON_INGOT`, `SAND -> GLASS`, logs -> `CHARCOAL`), two-way Chest storage, and resource-backed pitched-roof Cottages, Workshops, Smithies, Watchtowers, and Town Halls with heraldic Banners.
- **Pure-Vanilla Visual Inspector (`/vision`)**: Per-viewer glowing territorial Voronoi borders, citizen A* route trails & beacons, and packet-only `Display.TextDisplay` floating thought bubbles + crosshair mind reader.

## Modules
- `chronicles-protocol`: Shared Velocity/Paper Redis heartbeat & milestone DTOs.
- `chronicles-server`: Purpur `1.21.4` NMS simulation & world materializer (`kingdoms-1`).
- `chronicles-velocity`: Velocity proxy bridge, routing (`/chronicles`, `/kingdoms`, `/civ`), and player-count isolation.
- `chronicles-hub-agent`: Optional hub telemetry agent.

## Build
```bash
./gradlew build --no-daemon
```
