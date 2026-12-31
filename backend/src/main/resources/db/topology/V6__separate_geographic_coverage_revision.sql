-- Keep reviewed geometry and its original origin/profile when removing mutable hours
-- and the temporary operational flag from the geographic input revision.
SELECT pg_advisory_xact_lock(4872048);

UPDATE branch_zone_versions SET input_revision = regexp_replace(
    input_revision, '^([^|]+[|][^|]+[|](t|f|true|false))[|](t|f|true|false)[|][^|]+[|][^|]+[|]', E'\\1|')
WHERE input_revision ~ '^([^|]+[|][^|]+[|](t|f|true|false))[|](t|f|true|false)[|][^|]+[|][^|]+[|]';

UPDATE branch_zone_jobs SET input_revision = regexp_replace(
    input_revision, '^([^|]+[|][^|]+[|](t|f|true|false))[|](t|f|true|false)[|][^|]+[|][^|]+[|]', E'\\1|'),
    -- An old worker may still hold a claim carrying the obsolete revision.
    state=CASE WHEN state='RUNNING' THEN 'QUEUED' ELSE state END,
    due_at=CASE WHEN state='RUNNING' THEN now() ELSE due_at END,
    claim=NULL, lease_until=NULL
WHERE input_revision ~ '^([^|]+[|][^|]+[|](t|f|true|false))[|](t|f|true|false)[|][^|]+[|][^|]+[|]';

CREATE OR REPLACE FUNCTION rebuild_delivery_zone_partitions() RETURNS void LANGUAGE plpgsql AS $$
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
        JOIN branches b ON b.id = j.branch_id AND b.active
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

SELECT rebuild_delivery_zone_partitions();
