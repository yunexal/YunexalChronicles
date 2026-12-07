CREATE TABLE IF NOT EXISTS world_meta (
    node_id VARCHAR(32) PRIMARY KEY,
    world_seed BIGINT NOT NULL,
    total_ticks BIGINT NOT NULL DEFAULT 0,
    current_game_day INT NOT NULL DEFAULT 1,
    clean_shutdown BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS citizen_agents (
    agent_id INT PRIMARY KEY CHECK (agent_id >= 0 AND agent_id < 20000),
    agent_uuid UUID NOT NULL UNIQUE,
    alive_flag SMALLINT NOT NULL,
    lod_tier SMALLINT NOT NULL,
    first_name_id INT NOT NULL,
    dynasty_name_id INT NOT NULL,
    skin_variant_id SMALLINT NOT NULL,
    dimension_id SMALLINT NOT NULL,
    pos_x DOUBLE PRECISION NOT NULL,
    pos_y DOUBLE PRECISION NOT NULL,
    pos_z DOUBLE PRECISION NOT NULL,
    vel_x REAL NOT NULL,
    vel_y REAL NOT NULL,
    vel_z REAL NOT NULL,
    yaw REAL NOT NULL,
    pitch REAL NOT NULL,
    health REAL NOT NULL,
    max_health REAL NOT NULL,
    hunger REAL NOT NULL,
    kingdom_id INT NOT NULL,
    settlement_id INT NOT NULL,
    profession_id SMALLINT NOT NULL,
    birth_game_day SMALLINT NOT NULL,
    airborne_state_blob BYTEA,
    inventory_nbt BYTEA,
    updated_tick BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_citizen_agents_alive_kingdom
    ON citizen_agents (kingdom_id) WHERE alive_flag = 1;

CREATE TABLE IF NOT EXISTS citizen_personalities (
    agent_id INT PRIMARY KEY,
    greed REAL NOT NULL,
    bravery REAL NOT NULL,
    diligence REAL NOT NULL,
    gluttony REAL NOT NULL,
    loyalty REAL NOT NULL,
    ambition REAL NOT NULL,
    gossipiness REAL NOT NULL
);

CREATE TABLE IF NOT EXISTS citizen_social_edges (
    agent_id INT NOT NULL,
    slot_idx SMALLINT NOT NULL CHECK (slot_idx >= 0 AND slot_idx < 128),
    target_agent_id INT NOT NULL,
    affinity SMALLINT NOT NULL,
    trust SMALLINT NOT NULL,
    relation_flags SMALLINT NOT NULL,
    last_interact_day SMALLINT NOT NULL,
    PRIMARY KEY (agent_id, slot_idx)
);

CREATE TABLE IF NOT EXISTS settlement_warehouses (
    settlement_id INT PRIMARY KEY,
    kingdom_id INT NOT NULL,
    center_x INT NOT NULL,
    center_y INT NOT NULL,
    center_z INT NOT NULL,
    treasury_coins BIGINT NOT NULL DEFAULT 0,
    bed_capacity INT NOT NULL DEFAULT 16,
    stock_quantities INT4[] NOT NULL,
    target_quantities INT4[] NOT NULL,
    commodity_prices FLOAT4[] NOT NULL,
    updated_tick BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS active_build_projects (
    project_id SERIAL PRIMARY KEY,
    settlement_id INT NOT NULL,
    template_key VARCHAR(64) NOT NULL,
    origin_x INT NOT NULL,
    origin_y INT NOT NULL,
    origin_z INT NOT NULL,
    rotation SMALLINT NOT NULL DEFAULT 0,
    next_block_cursor INT NOT NULL DEFAULT 0,
    total_blocks INT NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE TABLE IF NOT EXISTS fallen_citizens_archive (
    deceased_uuid UUID PRIMARY KEY,
    full_name VARCHAR(64) NOT NULL,
    dynasty_name_id INT NOT NULL,
    kingdom_id INT NOT NULL,
    profession_id SMALLINT NOT NULL,
    birth_day SMALLINT NOT NULL,
    death_day SMALLINT NOT NULL,
    cause_of_death VARCHAR(96) NOT NULL,
    killer_uuid UUID,
    heir_uuid UUID,
    grave_x INT NOT NULL,
    grave_y INT NOT NULL,
    grave_z INT NOT NULL,
    died_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_fallen_dynasty
    ON fallen_citizens_archive (dynasty_name_id, death_day DESC);

CREATE TABLE IF NOT EXISTS named_relics (
    relic_id SERIAL PRIMARY KEY,
    item_uuid UUID NOT NULL UNIQUE,
    procedural_title VARCHAR(96) NOT NULL,
    relic_category SMALLINT NOT NULL,
    forged_by_uuid UUID,
    forged_day SMALLINT NOT NULL,
    total_kills INT NOT NULL DEFAULT 0,
    max_single_hit REAL NOT NULL DEFAULT 0,
    meters_flown BIGINT NOT NULL DEFAULT 0,
    current_holder_uuid UUID,
    holder_is_human BOOLEAN NOT NULL DEFAULT FALSE,
    last_known_x INT NOT NULL,
    last_known_z INT NOT NULL,
    last_sighted_day SMALLINT NOT NULL
);

CREATE TABLE IF NOT EXISTS relic_lineage_ledger (
    entry_id BIGSERIAL PRIMARY KEY,
    relic_id INT NOT NULL REFERENCES named_relics(relic_id) ON DELETE CASCADE,
    game_day SMALLINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    victim_name VARCHAR(64),
    world_x INT NOT NULL,
    world_z INT NOT NULL
);

CREATE TABLE IF NOT EXISTS active_courier_dispatches (
    dispatch_id BIGSERIAL PRIMARY KEY,
    courier_agent_id INT NOT NULL,
    sender_kingdom_id INT NOT NULL,
    target_kingdom_id INT NOT NULL,
    action_type SMALLINT NOT NULL,
    payload_rumor_id INT NOT NULL,
    dest_x INT NOT NULL,
    dest_z INT NOT NULL,
    status VARCHAR(16) NOT NULL
);

CREATE TABLE IF NOT EXISTS kingdoms (
    kingdom_id INT PRIMARY KEY CHECK (kingdom_id >= 0 AND kingdom_id < 512),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    kingdom_name VARCHAR(96) NOT NULL,
    regime SMALLINT NOT NULL,
    doctrine SMALLINT NOT NULL,
    ruler_agent_id INT,
    suzerain_kingdom_id INT NOT NULL DEFAULT -1,
    tax_rate REAL NOT NULL,
    law_strictness SMALLINT NOT NULL,
    capital_x INT NOT NULL,
    capital_y INT NOT NULL DEFAULT 68,
    capital_z INT NOT NULL,
    banner_seed BIGINT NOT NULL,
    founded_day SMALLINT NOT NULL
);

CREATE TABLE IF NOT EXISTS kingdom_relations (
    kingdom_a INT NOT NULL,
    kingdom_b INT NOT NULL,
    standing SMALLINT NOT NULL,
    status SMALLINT NOT NULL,
    casus_belli SMALLINT NOT NULL,
    war_exhaustion REAL NOT NULL DEFAULT 0,
    PRIMARY KEY (kingdom_a, kingdom_b)
);

CREATE TABLE IF NOT EXISTS active_caravans (
    caravan_id SERIAL PRIMARY KEY,
    origin_kingdom_id INT NOT NULL,
    dest_kingdom_id INT NOT NULL,
    leader_agent_id INT NOT NULL,
    escort_agent_ids INT4[] NOT NULL,
    cargo_manifest BYTEA NOT NULL,
    pos_x DOUBLE PRECISION NOT NULL,
    pos_z DOUBLE PRECISION NOT NULL,
    waypoint_index INT NOT NULL
);

CREATE TABLE IF NOT EXISTS pending_chunk_stamps (
    stamp_id BIGSERIAL PRIMARY KEY,
    dimension_id SMALLINT NOT NULL,
    chunk_x INT NOT NULL,
    chunk_z INT NOT NULL,
    stamp_type SMALLINT NOT NULL,
    local_payload BYTEA NOT NULL,
    created_day SMALLINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_pending_stamps_chunk
    ON pending_chunk_stamps (dimension_id, chunk_x, chunk_z);

CREATE TABLE IF NOT EXISTS kingdom_chronicle_entries (
    entry_id BIGSERIAL PRIMARY KEY,
    kingdom_id INT NOT NULL,
    game_day SMALLINT NOT NULL,
    severity SMALLINT NOT NULL,
    entry_text_uk TEXT NOT NULL,
    world_x INT NOT NULL,
    world_z INT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
