# Manual SQL for production

Schema changes are managed by Flyway in `src/main/resources/db/migration`
(`V1__baseline.sql` = production schema on 2026-10-15). Add a new
`V<n>__<description>.sql` file for every change and never edit a file that has
already been applied.

This folder keeps only the scripts that were run by hand in production for the
2026-12-01 refactor (V7-V11). Order and details: `docs/DB_SCHEMA.md`.

- `V20261201_db_refactor_diagnose.sql`: read-only check before V7-V11.
- `V20261201_stock_price_refactor.sql`: run by hand before deploying V11, because
  the table is too large for the deploy health check. `MigrationDataIntegrationTest`
  runs it against a test database.

The manual scripts from before Flyway (2026-04 to 2026-10) and their rollback
scripts were removed on 2026-12-02: V1 and V2 cover them, and the rollbacks no
longer matched the schema. They remain in git history.
