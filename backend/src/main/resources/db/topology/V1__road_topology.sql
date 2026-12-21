CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE branch_zone_policy (
    branch_id bigint PRIMARY KEY REFERENCES branches(id),
    mode text NOT NULL DEFAULT 'SHADOW' CHECK (mode IN ('SHADOW','PILOT')),
    max_ride_mins integer NOT NULL DEFAULT 30 CHECK (max_ride_mins BETWEEN 1 AND 30),
    preparation_mins integer NOT NULL DEFAULT 15 CHECK (preparation_mins BETWEEN 0 AND 120),
    CONSTRAINT branch_zone_policy_identity CHECK (branch_id > 0)
);

CREATE TABLE branch_zone_tiers (
    branch_id bigint NOT NULL REFERENCES branches(id),
    tier integer NOT NULL CHECK (tier BETWEEN 1 AND 3),
    enabled boolean NOT NULL DEFAULT true,
    fee numeric(12,2) NOT NULL DEFAULT 0 CHECK (fee >= 0),
    min_order numeric(12,2) NOT NULL DEFAULT 0 CHECK (min_order >= 0),
    PRIMARY KEY (branch_id, tier)
);

CREATE TABLE branch_zone_product_limits (
    branch_id bigint NOT NULL REFERENCES branches(id),
    product_id bigint NOT NULL REFERENCES products(id),
    max_ride_mins integer NOT NULL CHECK (max_ride_mins BETWEEN 1 AND 30),
    PRIMARY KEY (branch_id, product_id)
);

CREATE TABLE branch_zone_versions (
    id uuid PRIMARY KEY,
    branch_id bigint NOT NULL REFERENCES branches(id),
    origin geometry(Point,4326) NOT NULL,
    profile text NOT NULL,
    input_revision text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    previous_id uuid REFERENCES branch_zone_versions(id),
    UNIQUE (branch_id, id)
);

CREATE TABLE branch_zones (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    version_id uuid NOT NULL REFERENCES branch_zone_versions(id),
    tier integer NOT NULL CHECK (tier BETWEEN 1 AND 3),
    source text NOT NULL CHECK (source IN ('AUTO_ISOCHRONE','FALLBACK_BUFFER','MANUAL_OVERRIDE')),
    geom geometry(MultiPolygon,4326) NOT NULL,
    CHECK (NOT ST_IsEmpty(geom) AND ST_IsValid(geom)),
    UNIQUE (version_id, tier)
);
CREATE INDEX branch_zones_geom_gist ON branch_zones USING gist (geom);

CREATE INDEX branch_topology_neighbors_gist
    ON branches USING gist ((ST_SetSRID(ST_MakePoint(longitude,latitude),4326)::geography))
    WHERE active AND operational AND latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180;

CREATE TABLE branch_zone_jobs (
    branch_id bigint PRIMARY KEY REFERENCES branches(id),
    input_revision text NOT NULL,
    state text NOT NULL CHECK (state IN ('QUEUED','RUNNING','READY','UNAVAILABLE')),
    claim uuid,
    due_at timestamptz NOT NULL,
    lease_until timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    draft_id uuid,
    published_id uuid,
    reset_overrides boolean NOT NULL DEFAULT false,
    FOREIGN KEY (branch_id, draft_id) REFERENCES branch_zone_versions(branch_id, id),
    FOREIGN KEY (branch_id, published_id) REFERENCES branch_zone_versions(branch_id, id)
);
CREATE INDEX branch_zone_jobs_due ON branch_zone_jobs (due_at) WHERE state IN ('QUEUED','RUNNING');
CREATE INDEX branch_zone_versions_origin_gist ON branch_zone_versions USING gist ((origin::geography));

CREATE TABLE branch_zone_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id bigint NOT NULL REFERENCES branches(id),
    action text NOT NULL,
    actor text NOT NULL,
    version_id uuid REFERENCES branch_zone_versions(id),
    recorded_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE branch_zone_partitions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    geom geometry(MultiPolygon,4326) NOT NULL,
    zone_ids bigint[] NOT NULL,
    CHECK (cardinality(zone_ids) > 0 AND NOT ST_IsEmpty(geom) AND ST_IsValid(geom))
);
CREATE INDEX branch_zone_partitions_geom_gist ON branch_zone_partitions USING gist (geom);

CREATE TABLE branch_pairs (
    branch_a bigint NOT NULL REFERENCES branches(id),
    branch_b bigint NOT NULL REFERENCES branches(id),
    straight_metres double precision NOT NULL,
    road_metres double precision,
    ride_seconds double precision,
    paired boolean NOT NULL,
    verified_at timestamptz,
    PRIMARY KEY (branch_a, branch_b),
    CHECK (branch_a < branch_b)
);

-- Assemble disjoint faces while retaining each face's complete candidate tier set.
-- All callers hold the same transaction advisory lock for publication.
CREATE FUNCTION rebuild_delivery_zone_partitions() RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    incoming record;
    existing record;
    rest geometry;
    shared geometry;
    exclusive geometry;
BEGIN
    DELETE FROM branch_zone_partitions;
    FOR incoming IN
        SELECT z.id, z.geom FROM branch_zones z
        JOIN branch_zone_jobs j ON j.published_id = z.version_id
        JOIN branches b ON b.id = j.branch_id AND b.active AND b.operational
        JOIN branch_zone_versions v ON v.id = z.version_id
        WHERE z.source <> 'FALLBACK_BUFFER' AND v.expires_at > statement_timestamp()
          AND v.input_revision = j.input_revision
          AND v.origin = ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326)
        ORDER BY j.branch_id, z.tier
    LOOP
        rest := incoming.geom;
        FOR existing IN
            SELECT p.* FROM branch_zone_partitions p
            WHERE p.geom && incoming.geom AND ST_Intersects(p.geom, incoming.geom)
        LOOP
            shared := ST_Multi(ST_CollectionExtract(ST_Intersection(existing.geom, incoming.geom, 0.0000001), 3));
            IF NOT ST_IsEmpty(shared) THEN
                exclusive := ST_Multi(ST_CollectionExtract(ST_Difference(existing.geom, incoming.geom, 0.0000001), 3));
                IF ST_IsEmpty(exclusive) THEN
                    DELETE FROM branch_zone_partitions WHERE id = existing.id;
                ELSE
                    UPDATE branch_zone_partitions SET geom = exclusive WHERE id = existing.id;
                END IF;
                INSERT INTO branch_zone_partitions(geom, zone_ids)
                    VALUES (shared, array_append(existing.zone_ids, incoming.id));
                rest := ST_Multi(ST_CollectionExtract(ST_Difference(rest, existing.geom, 0.0000001), 3));
            END IF;
        END LOOP;
        IF NOT ST_IsEmpty(rest) THEN
            INSERT INTO branch_zone_partitions(geom, zone_ids) VALUES (rest, ARRAY[incoming.id]);
        END IF;
    END LOOP;
END $$;

CREATE TABLE branch_zone_pair_evidence (
    version_id uuid NOT NULL REFERENCES branch_zone_versions(id),
    other_branch bigint NOT NULL REFERENCES branches(id),
    other_origin geometry(Point,4326) NOT NULL,
    straight_metres double precision NOT NULL,
    road_metres double precision,
    ride_seconds double precision,
    measured_at timestamptz,
    PRIMARY KEY (version_id, other_branch)
);
