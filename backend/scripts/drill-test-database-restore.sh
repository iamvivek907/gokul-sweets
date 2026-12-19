#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "Pass the disposable CI PostgreSQL container ID." >&2
    exit 2
fi
container_id=$1
source_db=restaurant_test
restore_db=gokul_restore_drill
drill_user=gokul_test
archive=$(mktemp)
restore_created=false
cleanup() {
    rm -f -- "$archive"
    if [[ "$restore_created" == true ]]; then
        docker exec "$container_id" dropdb -U "$drill_user" "$restore_db"
    fi
}
trap cleanup EXIT

# Create a new database. An existing database with this name causes the drill to stop.
docker exec "$container_id" createdb -U "$drill_user" "$restore_db"
restore_created=true
docker exec "$container_id" pg_dump -U "$drill_user" -Fc "$source_db" >"$archive"
docker exec -i "$container_id" pg_restore -U "$drill_user" --exit-on-error --no-owner \
    -d "$restore_db" <"$archive"

probe="SELECT (SELECT max(installed_rank) FROM flyway_schema_history WHERE success),
              (SELECT count(*) FROM branches),
              (SELECT count(*) FROM delivery_trips),
              (SELECT count(*) FROM customer_support_cases),
              (SELECT count(*) FROM delivery_branch_offer_rollout);"
source_counts=$(docker exec "$container_id" psql -U "$drill_user" -d "$source_db" -At -c "$probe")
restored_counts=$(docker exec "$container_id" psql -U "$drill_user" -d "$restore_db" -At -c "$probe")
if [[ -z "$source_counts" || "$source_counts" != "$restored_counts" ]]; then
    echo "Restored migration or operational row counts differ from the disposable source." >&2
    exit 1
fi
echo "Disposable PostgreSQL restore verified migration history and branch, trip, support, and rollout counts."
