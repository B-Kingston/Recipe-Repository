# sqlite

The Blood SQLite layer over `pkg/bsqlite` (`sql.Db`, migrations, and driver checks).

`--check-db PATH` opens a private copy with `trusted: false` and also checks it with C
SQLite's `PRAGMA integrity_check`, `quick_check` and `foreign_key_check` through
`pi/check-db.py`; if Python or its sqlite3 module is missing, it reports an error and
never says `ok`.

Migration `0100_portable_sync_triggers.sql` also adds `sync_deletions`, `sync_changes`
and `sync_photo_index_doc` for backup verification and sync lookup, plus the per-device
`sync_devices.ignored_recipes` count used by the Settings Devices notice. The planned cutover order is first Rust with 0100, then Blood: take a checked backup,
confirm the live database is still at migration 34, start a Rust build containing the same
0100 once, stop it, then start Blood. After 0100 has been applied, only a Rust build that
knows migration 0100 can open the database again (older builds stop with
`VersionMissing(100)`).
