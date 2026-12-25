# Blood backend

The Rust backend in `../src`, being rewritten in Blood 0.0.22. Plan and decisions:
`../docs/blood-plan.md`. The Rust code is the specification and is not changed.

- Packages live in `pkg/<name>/`, one `package.blood` each, with the smallest `caps`.
- Builds and tests run in Docker through `tools/bd CMD`; `tools/gate` is the finish gate.
- Load the `blood` skill before writing Blood. Look signatures up; do not guess them.
  Blood's source is at `/tmp/opencode/ref/blood-src` (read only, tag v0.0.22).
- A runtime trap ends the whole server. On anything a request, a file, a child process or
  the database can influence, use the forms that fail: `get_view`, `checked_*`, `?`.
- Failures are typed and carry enough to log. Secrets never reach a log, an error or argv.
- Crypto and TLS are Blood's own (`std.crypto`, `pkg/tls`, `pkg/http`); SQLite is Blood's `bsqlite`.
- Native code goes through one small FFI package with a Blood `service` in front of it.
- Never touch the live database, the live containers or `~/recipe-backups`.
- Log problems in Blood itself in `../docs/blood-bugs.md`, with a minimal reproduction.
- Never weaken, skip or delete a test to get a pass. Never report a stub as done.
