# vectors-rs

Golden vectors for the Java security code, computed by the Rust `api` crate itself (not by a re-implementation).
`gen <dir>` writes `crypto, argon2, jwt, auth, uploads, net, time, backup, keys .json`; `check <file>` verifies access and step-up tokens, Argon2 hashes,
ciphertexts, owner codes, MKB1 backups and MKK1 keys bundles the Java side made (`ExportForRustTest` writes that file).

In place it builds against the repository's `backend/crates/api` (this directory is outside the backend workspace).
The fixtures must come from the commit in `../../SYNCED_FROM`, so check that commit out (or build a copy whose `api` path
points at an archive of it) and use the backend's lockfile so every crypto crate has the released version:

```sh
cd backend-java/parity/vectors-rs
cp ../../../backend/Cargo.lock . && cargo build --release
./target/release/uzipsa-vectors gen ../../api/src/test/resources/vectors          # then commit the JSON
cd ../.. && VECTORS_EXPORT=$PWD/java.json ./gradlew :api:test --tests '*ExportForRustTest' --rerun
parity/vectors-rs/target/release/uzipsa-vectors check java.json                  # exit 0 = Rust accepts every Java artefact
```

Random parts (Rust-made ciphertexts, hashes, issued tokens) differ on every run; the Java tests check them by meaning
(decrypt, verify, re-issue at the same `iat`), and the fixed-input parts byte for byte.
