#!/bin/sh
set -eu

/flyway/flyway -locations=filesystem:/popeye/schema migrate

migrations=$(mktemp -d)
trap 'rm -rf "$migrations"' 0
version=7
for batch in 01 02 03 04 05; do
    number=$(printf '%02d' "$version")
    cat "/popeye/seed/$batch.sql" /popeye/seed/apply-with-end-time.sql \
        > "$migrations/V${number}__seed_popups_with_end_time_${batch}.sql"
    version=$((version + 1))
done

# Leave the legacy V01–V06 history intact. It relies on the retired operation_end_date column.
/flyway/flyway "-locations=filesystem:$migrations" -table=flyway_dev_seed_end_time_history \
    -baselineOnMigrate=true -baselineVersion=6 migrate
