//! Client-side cloud sync cryptography (sync/SCHEMA.md "End-to-end
//! encryption"): AES-256-GCM document and blob envelopes, HMAC-SHA256 cloud
//! blob ids, and the Argon2id-wrapped library key. Key material is never
//! logged or rendered; the hub only ever sees ciphertext.

use argon2::{Algorithm, Argon2, Params, Version};
use base64::{
    Engine as _, engine::general_purpose::STANDARD as BASE64,
    engine::general_purpose::URL_SAFE_NO_PAD as BASE64URL,
};
use rand_core::{OsRng, RngCore};
use ring::{
    aead::{AES_256_GCM, Aad, LessSafeKey, Nonce, UnboundKey},
    hmac,
};
use serde::{Deserialize, Serialize};
use serde_json::Value;

pub(crate) const LIBRARY_KEY_BYTES: usize = 32;
const NONCE_BYTES: usize = 12;
const SALT_BYTES: usize = 16;
const WRAP_ALG: &str = "argon2id-aes256gcm";
const WRAP_AAD: &[u8] = b"recipe-repository-key-v1";
pub(crate) const WRAP_M: u32 = 65536;
pub(crate) const WRAP_T: u32 = 3;
pub(crate) const WRAP_P: u32 = 1;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub(crate) struct WrappedKey {
    pub(crate) alg: String,
    pub(crate) salt: String,
    pub(crate) m: u32,
    pub(crate) t: u32,
    pub(crate) p: u32,
    pub(crate) nonce: String,
    pub(crate) ct: String,
}

pub(crate) fn random_bytes(length: usize) -> Vec<u8> {
    let mut bytes = vec![0u8; length];
    OsRng.fill_bytes(&mut bytes);
    bytes
}

pub(crate) fn new_library_key() -> [u8; LIBRARY_KEY_BYTES] {
    let mut key = [0u8; LIBRARY_KEY_BYTES];
    OsRng.fill_bytes(&mut key);
    key
}

pub(crate) fn sha256_hex(bytes: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    format!("{:x}", Sha256::digest(bytes))
}

pub(crate) fn hmac_sha256_hex(key: &[u8], bytes: &[u8]) -> String {
    let signing = hmac::Key::new(hmac::HMAC_SHA256, key);
    let tag = hmac::sign(&signing, bytes);
    tag.as_ref()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

pub(crate) fn blob_id(library_key: &[u8; LIBRARY_KEY_BYTES], jpeg: &[u8]) -> String {
    hmac_sha256_hex(library_key, jpeg)
}

fn seal_with_nonce(
    key: &[u8],
    plaintext: &[u8],
    aad: &[u8],
    nonce: [u8; NONCE_BYTES],
) -> std::result::Result<Vec<u8>, String> {
    let unbound = UnboundKey::new(&AES_256_GCM, key).map_err(|_| "invalid key".to_string())?;
    let key = LessSafeKey::new(unbound);
    let mut in_out = plaintext.to_vec();
    key.seal_in_place_append_tag(
        Nonce::assume_unique_for_key(nonce),
        Aad::from(aad),
        &mut in_out,
    )
    .map_err(|_| "could not encrypt".to_string())?;
    let mut sealed = Vec::with_capacity(NONCE_BYTES + in_out.len());
    sealed.extend_from_slice(&nonce);
    sealed.extend_from_slice(&in_out);
    Ok(sealed)
}

pub(crate) fn open_sealed(
    key: &[u8],
    sealed: &[u8],
    aad: &[u8],
) -> std::result::Result<Vec<u8>, String> {
    if sealed.len() < NONCE_BYTES + 16 {
        return Err("ciphertext is too short".into());
    }
    let mut nonce = [0u8; NONCE_BYTES];
    nonce.copy_from_slice(&sealed[..NONCE_BYTES]);
    let unbound = UnboundKey::new(&AES_256_GCM, key).map_err(|_| "invalid key".to_string())?;
    let key = LessSafeKey::new(unbound);
    let mut in_out = sealed[NONCE_BYTES..].to_vec();
    let plaintext = key
        .open_in_place(
            Nonce::assume_unique_for_key(nonce),
            Aad::from(aad),
            &mut in_out,
        )
        .map_err(|_| "could not decrypt".to_string())?;
    Ok(plaintext.to_vec())
}

pub(crate) fn seal_document_body(
    library_key: &[u8; LIBRARY_KEY_BYTES],
    doc_id: &str,
    kind: &str,
    json: &[u8],
) -> std::result::Result<String, String> {
    let mut nonce = [0u8; NONCE_BYTES];
    OsRng.fill_bytes(&mut nonce);
    let aad = format!("{doc_id}|{kind}");
    let sealed = seal_with_nonce(library_key, json, aad.as_bytes(), nonce)?;
    Ok(BASE64.encode(sealed))
}

pub(crate) fn open_document_body(
    library_key: &[u8; LIBRARY_KEY_BYTES],
    doc_id: &str,
    kind: &str,
    encoded: &str,
) -> std::result::Result<Vec<u8>, String> {
    let sealed = BASE64
        .decode(encoded.trim())
        .map_err(|_| "document body is not base64".to_string())?;
    let aad = format!("{doc_id}|{kind}");
    open_sealed(library_key, &sealed, aad.as_bytes())
}

pub(crate) fn seal_blob(
    library_key: &[u8; LIBRARY_KEY_BYTES],
    blob_id: &str,
    jpeg: &[u8],
) -> std::result::Result<Vec<u8>, String> {
    let mut nonce = [0u8; NONCE_BYTES];
    OsRng.fill_bytes(&mut nonce);
    seal_with_nonce(library_key, jpeg, blob_id.as_bytes(), nonce)
}

pub(crate) fn open_blob(
    library_key: &[u8; LIBRARY_KEY_BYTES],
    blob_id: &str,
    encrypted: &[u8],
) -> std::result::Result<Vec<u8>, String> {
    open_sealed(library_key, encrypted, blob_id.as_bytes())
}

fn derive_kek(
    passphrase: &str,
    salt: &[u8],
    m: u32,
    t: u32,
    p: u32,
) -> std::result::Result<Vec<u8>, String> {
    if salt.len() != SALT_BYTES {
        return Err("salt must be 16 bytes".into());
    }
    if m == 0 || t == 0 || p == 0 {
        return Err("invalid key derivation parameters".into());
    }
    let params = Params::new(m, t, p, Some(LIBRARY_KEY_BYTES))
        .map_err(|_| "invalid key derivation parameters".to_string())?;
    let argon = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut out = vec![0u8; LIBRARY_KEY_BYTES];
    argon
        .hash_password_into(passphrase.as_bytes(), salt, &mut out)
        .map_err(|_| "could not derive the key".to_string())?;
    Ok(out)
}

pub(crate) fn wrap_key(
    library_key: &[u8; LIBRARY_KEY_BYTES],
    passphrase: &str,
) -> std::result::Result<WrappedKey, String> {
    wrap_key_with(library_key, passphrase, WRAP_M, WRAP_T, WRAP_P)
}

pub(crate) fn wrap_key_with(
    library_key: &[u8; LIBRARY_KEY_BYTES],
    passphrase: &str,
    m: u32,
    t: u32,
    p: u32,
) -> std::result::Result<WrappedKey, String> {
    let salt = random_bytes(SALT_BYTES);
    let nonce_bytes = random_bytes(NONCE_BYTES);
    let mut nonce = [0u8; NONCE_BYTES];
    nonce.copy_from_slice(&nonce_bytes);
    let kek = derive_kek(passphrase, &salt, m, t, p)?;
    let sealed = seal_with_nonce(&kek, library_key, WRAP_AAD, nonce)?;
    Ok(WrappedKey {
        alg: WRAP_ALG.into(),
        salt: BASE64.encode(&salt),
        m,
        t,
        p,
        nonce: BASE64.encode(nonce),
        ct: BASE64.encode(&sealed[NONCE_BYTES..]),
    })
}

pub(crate) fn unwrap_key(
    wrapped: &WrappedKey,
    passphrase: &str,
) -> std::result::Result<[u8; LIBRARY_KEY_BYTES], String> {
    if wrapped.alg != WRAP_ALG {
        return Err("unsupported wrapped key algorithm".into());
    }
    let salt = BASE64
        .decode(&wrapped.salt)
        .map_err(|_| "wrapped key salt is not base64".to_string())?;
    let nonce = BASE64
        .decode(&wrapped.nonce)
        .map_err(|_| "wrapped key nonce is not base64".to_string())?;
    let ct = BASE64
        .decode(&wrapped.ct)
        .map_err(|_| "wrapped key ciphertext is not base64".to_string())?;
    if nonce.len() != NONCE_BYTES || ct.len() < 16 {
        return Err("wrapped key is malformed".into());
    }
    let kek = derive_kek(passphrase, &salt, wrapped.m, wrapped.t, wrapped.p)?;
    let mut sealed = Vec::with_capacity(NONCE_BYTES + ct.len());
    sealed.extend_from_slice(&nonce);
    sealed.extend_from_slice(&ct);
    let opened = open_sealed(&kek, &sealed, WRAP_AAD)?;
    opened
        .try_into()
        .map_err(|_| "unwrapped key has the wrong size".to_string())
}

pub(crate) fn encode_key_qr(library_key: &[u8; LIBRARY_KEY_BYTES]) -> String {
    format!("rrkey:1:{}", BASE64URL.encode(library_key))
}

pub(crate) fn parse_key_qr(text: &str) -> Option<[u8; LIBRARY_KEY_BYTES]> {
    let rest = text.trim().strip_prefix("rrkey:1:")?;
    let bytes = BASE64URL.decode(rest.trim()).ok()?;
    bytes.try_into().ok()
}

pub(crate) fn encode_library_key(library_key: &[u8; LIBRARY_KEY_BYTES]) -> String {
    BASE64.encode(library_key)
}

pub(crate) fn decode_library_key(stored: &str) -> Option<[u8; LIBRARY_KEY_BYTES]> {
    let bytes = BASE64.decode(stored.trim()).ok()?;
    bytes.try_into().ok()
}

/// Parses a `WrappedKey` JSON value, rejecting anything the hub/store should
/// not hold. Returns None for JSON null, Err for malformed.
pub(crate) fn parse_wrapped_key(value: &Value) -> std::result::Result<Option<WrappedKey>, String> {
    if value.is_null() {
        return Ok(None);
    }
    let wrapped: WrappedKey = serde_json::from_value(value.clone())
        .map_err(|_| "wrapped key is malformed".to_string())?;
    if wrapped.alg != WRAP_ALG {
        return Err("unsupported wrapped key algorithm".into());
    }
    let salt = BASE64
        .decode(&wrapped.salt)
        .map_err(|_| "wrapped key salt is not base64".to_string())?;
    let nonce = BASE64
        .decode(&wrapped.nonce)
        .map_err(|_| "wrapped key nonce is not base64".to_string())?;
    let ct = BASE64
        .decode(&wrapped.ct)
        .map_err(|_| "wrapped key ciphertext is not base64".to_string())?;
    if salt.len() != SALT_BYTES || nonce.len() != NONCE_BYTES || ct.len() < 16 || ct.len() > 4096 {
        return Err("wrapped key is malformed".into());
    }
    if wrapped.m == 0 || wrapped.t == 0 || wrapped.p == 0 {
        return Err("wrapped key parameters are invalid".into());
    }
    Ok(Some(wrapped))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn aes_256_gcm_matches_nist_empty_plaintext_vector() {
        // NIST GCM test case: K=0^256, IV=0^96, P="", A="" -> T=530f8a...
        let sealed = seal_with_nonce(&[0u8; 32], &[], &[], [0u8; 12]).unwrap();
        assert_eq!(
            sealed[12..]
                .iter()
                .map(|b| format!("{b:02x}"))
                .collect::<String>(),
            "530f8afbc74536b9a963b4f1c4cb738b"
        );
    }
}
