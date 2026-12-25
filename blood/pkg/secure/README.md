# secure

Crypto service for the Blood port. Uses Blood's own `std.crypto` (no FFI).

- `secure.Crypto` — password hashing/verification with PHC `$argon2id$` strings,
  Argon2/Argon2id, AES-256-GCM seal/open (raw ciphertext+tag and `nonce || ciphertext || tag`
  blobs via `seal_with_nonce`/`seal_random` + `open_sealed`), HMAC-SHA-256, HKDF-SHA-256/SHA-384,
  SHA-256/SHA-384, random bytes, constant-time compare, base64 in both RFC 4648 alphabets
  with/without padding, and hex.
- `secure.Crypto.Live` — live layer with two separate Argon2 permit pools:
  password sign-in hashing/verification uses `ARGON2_DEFAULT_MAX_CONCURRENT` (2) permits, and
  key derivation (`argon2`, `argon2id`) uses its own single permit. Sign-in callers that wait
  while more than `MAX_WAITING_ARGON2` (16) callers are already queued get the typed
  `CryptoError.Busy` (map it to HTTP 503); `hash_password`,
  `verify_password_checked` and `verify_or_dummy` surface it. `Busy` means no Argon2 work was
  done: **it is not a failed sign-in and must not count against sign-in rate limits**.
- `secure.Crypto.LiveWithLimit(n)` — same split pools, with the sign-in pool set to n
  (`0` -> 1, clamped to 32); key derivation stays at one permit.
- `secure.verify_or_dummy(stored: Option<str>, password: str)` — verifies a known hash or runs
  the same Argon2 cost with a dummy salt/tag for `None` (unknown account), always returning
  false for `None`, matching Rust `auth.rs::check_password`.
- `secure.seal_random(key, aad, plaintext)` — generates a fresh random 12-byte nonce and
  returns the `nonce || ciphertext || tag` envelope; `seal_with_nonce` remains for vectors.
- `secure.CryptoStats` — `in_flight()` / `max_in_flight()` / `waiting()` across both Argon2
  pools.

Password hashes use the Rust `argon2` crate 0.5 defaults: Argon2id, v=19, m=19456 KiB, t=2, p=1,
16-byte random salt, 32-byte tag, standard base64 without padding in the PHC fields.
`verify_password_checked` returns false (without trapping) for wrong passwords,
malformed/unsupported PHC strings, invalid base64, and parameters outside the package's caps
(`ARGON2_MAX_MEM_KIB = 262144`, `ARGON2_MAX_ITERATIONS = 16`, `ARGON2_MAX_PARALLELISM = 16`,
`ARGON2_MAX_OUT_LEN = 64`). `argon2id` is the cloud key-derivation entry point and accepts only
the app's parameters (`KEY_DERIVATION_MEM_KIB = 65536`, `KEY_DERIVATION_ITERATIONS = 3`,
`KEY_DERIVATION_PARALLELISM = 1`, 16-byte salt, 32-byte output); use `argon2` with an explicit
`Argon2Variant` for arbitrary vectors within the caps. A hub-supplied wrapped key that asks for
larger parameters is refused, limiting work to about 0.2 s at one permit.

Known format limits vs Rust: passwords longer than `INPUT_MAX_BYTES` (1 MiB) fail
`CryptoError.InputTooLong` (Rust's Argon2 accepts them), and stored PHC strings must have
exactly `$argon2id$v=19$m=...,t=...,p=...$salt$tag` with no `keyid`/`data` fields (the Rust auth
code never writes those other forms). Missing roots, salts or tags outside the caps are refused.

Wiring:

```blood
provide { std.sys.Random.Live, secure.Crypto.Live } { ... }
```

Errors (`secure.CryptoError`) are Copy unit enums and never carry secrets. Working buffers inside
`std.crypto` and wrapper-derived keys/tags are zeroized with `std.crypto.Wipe`/`volatile_zero`;
password slices supplied by callers are borrowed, not mutated.

## Proof fixtures

- `testdata/rust_fixtures.txt` was produced by
  `pkg/secure/tools/rust_oracle` (Rust 1.88, exact crates from the repo `Cargo.lock`, including the
  real `src/cloud_sync/crypto.rs` and the `auth.rs` password hashing code).
- `testdata/blood_fixtures.txt` was produced by the Blood implementation and verified by the same
  Rust oracle (`cargo run --release -- verify-blood path/to/blood_fixtures.txt`).
- `cross_tests.blood` opens/verifies the Rust fixtures in Blood; `crypto_tests.blood` holds RFC
  9106, NIST SP 800-38D, RFC 4231, RFC 5869 and FIPS 180 vectors plus rejection tests,
  timing/memory tests for constant-time compare and tag wipes, sign-in queue and key-pool
  limits.
