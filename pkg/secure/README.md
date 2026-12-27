# secure

Password hashing over Blood's own `std.crypto` (no FFI).

- `secure.Crypto` — `hash_password`, `verify_password_checked` and `verify_or_dummy` with PHC
  `$argon2id$` strings. `verify_or_dummy(None, password)` runs the same Argon2 cost for an unknown
  account and returns false.
- `secure.Crypto.Live` — at most `ARGON2_DEFAULT_MAX_CONCURRENT` (2) Argon2 calls at once. A caller
  arriving while more than `MAX_WAITING_ARGON2` (16) are queued gets `CryptoError.Busy` (answer
  503). No Argon2 work was done: **it is not a failed sign-in and must not count against sign-in
  rate limits**.
- `secure.CryptoStats` — `in_flight()`, `max_in_flight()` and `waiting()`.

Hashes are Argon2id, v=19, m=19456 KiB, t=2, p=1, a 16-byte random salt and a 32-byte tag, in
unpadded standard base64. Stored passwords from the server this one replaced have the same form
(`testdata/rust_fixtures.txt` checks that they still verify).

Verification returns false for a wrong password, a malformed or unsupported PHC string (it must be
exactly `$argon2id$v=19$m=...,t=...,p=...$salt$tag`) and parameters outside the caps
(`ARGON2_MAX_MEM_KIB = 262144`, `ARGON2_MAX_ITERATIONS = 16`, `ARGON2_MAX_PARALLELISM = 16`,
`ARGON2_MAX_OUT_LEN = 64`). Hashing a password longer than `INPUT_MAX_BYTES` (1 MiB) fails with
`CryptoError.InputTooLong`.
