# Blood port status

The Blood port has run the live app since 2026-12-25. Commit names below refer to the
port's private work branches.

## Merged and frozen

- `4d5785e` merges `blood-import` `ff1ea53` into `blood-join` (upstream
  `html_template` import, sealed-template render pool, query caching, writer
  transactions and stale-reader fixes).
- `8fd80d9` clears cached model catalogues on endpoint deletion and account
  deletion, and adds memory-invalidation coverage for accounts, sessions,
  devices, settings and group changes.
- The final docs/cleanup commit follows these; no code changes after the
  frozen gate.

Migration `migrations/0100_portable_sync_triggers.sql` is frozen.

## In-memory facts and invalidation

- `web.LiveTokens`: session hashes are added on setup, login and account
  creation, removed on logout, sign-out-everywhere, password change, account
  deletion, expired-session cleanup and hourly prune; device hashes and owners
  follow pairing, login, device removal, self-revocation, password change,
  account deletion and logout-all.
- Model catalogues: `setup.ModelStore` and `aiworker.Worker` are both cleared
  when an endpoint is deleted and for every endpoint of a deleted account.
- Group grants and membership changes resolve from the database immediately;
  no cached shared-AI access survives revocation or leaving a group.

## Verification

- `blood check`: `ok`.
- Uncached `blood test --timeout 180` (`BLOOD_NO_VERDICT_CACHE=1`): **1278/1278
  passed**.
- Full parity (`rr-parity-rust:main` vs `rr-parity-blood:join`,
  `--migration migrations/0100_portable_sync_triggers.sql --no-mail`):
  **38/49 scenarios passed, 927 steps, 146/146 routes requested, 197 s**,
  11 dropped by design, 0 failed.
- Reviewer 5,000-request sync differential (`zz_f2_diff5000.ts`, header names
  normalised as in the parity harness): **4,780 exact**, 207 invalid-image
  wording differences (`That file is not an image this server can process.`
  vs `The uploaded bytes are not a supported image.`), plus 13 non-compared
  random/settings/live probes; all 5,000 completed. Remaining DB snapshot
  differ only in the intended 0100 schema additions and generated ids/rows.
- Complete browser e2e parity (`REBUILD=1 ./e2e-parity/run.sh`): **848 checks,
  177 differences** (153 established API-key-only onboarding/settings/browser
  differences, plus 12 `page:reset-expired` and 12 `page:verify-expired`
  intentional no-mail wording differences).
- Media proof (`blood/tools/media_proof.py --build`): **PROOF OK**.
- Copy of the live `main` database upgraded by Rust step 1 image
  (`recipe-step1:final`, main `3d9a3d2` + 0100): Blood production image
  `rr-prod-blood:final` started healthy — `/healthz` `ok`, `/login` 200
  (1295 bytes), `--healthcheck` rc 0.
- `blood/cutover`: `test_fingerprint.py` **5/5 passed**.
