#!/bin/sh
set -eu

/flyway/flyway -locations=filesystem:/popeye/schema migrate

migrations=$(mktemp -d)
for batch in 01 02 03 04 05; do
    cat "/popeye/seed/$batch.sql" /popeye/seed/apply.sql \
        > "$migrations/V${batch}__seed_popup_batch_${batch}.sql"
done
cp /popeye/seed/V06__set_seeded_popup_end_times.sql "$migrations/"

# Keep fixtures out of the application's schema migration history.
/flyway/flyway "-locations=filesystem:$migrations" -table=flyway_dev_seed_history \
    -baselineOnMigrate=true -baselineVersion=0 migrate
