use argon2::{Argon2, PasswordHasher, PasswordVerifier, password_hash::PasswordHash};
use base64::{Engine as _, engine::general_purpose::STANDARD as BASE64};
use std::collections::HashMap;
use std::env;
use std::fs;

#[path = "../../../../../../src/cloud_sync/crypto.rs"]
mod crypto;

const PASSPHRASE: &str = "correct horse battery staple";
const BLOB_ID: &str = "blob-abc-123";
const DOC_ID: &str = "doc-123";
const KIND: &str = "recipe";
const JSON: &[u8] = br#"{"title":"Soup","steps":["Boil"]}"#;
const JPEG: &[u8] = &[0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46];

fn key() -> [u8; 32] {
    let mut k = [0u8; 32];
    for i in 0..32 { k[i] = i as u8; }
    k
}

// Same as src/auth.rs hash_password / verify_password (argon2 default parameters).
fn hash_password(password: &str) -> Result<String, String> {
    let salt = argon2::password_hash::SaltString::generate(&mut rand_core::OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|hash| hash.to_string())
        .map_err(|error| error.to_string())
}

fn verify_password(password: &str, stored: &str) -> bool {
    PasswordHash::new(stored)
        .map(|parsed| Argon2::default().verify_password(password.as_bytes(), &parsed).is_ok())
        .unwrap_or(false)
}

fn emit_fixtures() {
    let k = key();
    println!("rust_passphrase\t{}", PASSPHRASE);
    println!("rust_phc\t{}", hash_password(PASSPHRASE).unwrap());
    println!("rust_phc_empty\t{}", hash_password("").unwrap());
    println!("rust_key_b64\t{}", crypto::encode_library_key(&k));
    println!("rust_key_qr\t{}", crypto::encode_key_qr(&k));
    println!("rust_sha256_hex\t{}", crypto::sha256_hex(b"abc"));
    println!("rust_hmac_hex\t{}", crypto::hmac_sha256_hex(&k, b"message"));
    println!("rust_blob_id_hex\t{}", crypto::blob_id(&k, JPEG));
    let sealed = crypto::seal_blob(&k, BLOB_ID, JPEG).unwrap();
    println!("rust_blob_b64\t{}", BASE64.encode(&sealed));
    let doc = crypto::seal_document_body(&k, DOC_ID, KIND, JSON).unwrap();
    println!("rust_doc_body_b64\t{}", doc);
    let wrapped = crypto::wrap_key_with(&k, PASSPHRASE, crypto::WRAP_M, crypto::WRAP_T, crypto::WRAP_P).unwrap();
    println!("rust_wrapped_json\t{}", serde_json::to_string(&wrapped).unwrap());
    println!("rust_wrap_alg\t{}", wrapped.alg);
    println!("rust_wrap_salt\t{}", wrapped.salt);
    println!("rust_wrap_nonce\t{}", wrapped.nonce);
    println!("rust_wrap_ct\t{}", wrapped.ct);
    println!("rust_wrap_m\t{}", wrapped.m);
    println!("rust_wrap_t\t{}", wrapped.t);
    println!("rust_wrap_p\t{}", wrapped.p);
}

fn load(path: &str) -> HashMap<String, String> {
    let text = fs::read_to_string(path).expect("read blood fixture");
    let mut map = HashMap::new();
    for line in text.lines() {
        if let Some((k, v)) = line.split_once('\t') {
            map.insert(k.to_string(), v.to_string());
        }
    }
    map
}

fn verify_blood(path: &str) {
    let map = load(path);
    let k = key();

    assert!(verify_password(PASSPHRASE, &map["blood_phc"]));
    assert!(!verify_password("wrong password", &map["blood_phc"]));
    assert!(verify_password("", &map["blood_phc_empty"]));
    assert_eq!(map["blood_key_b64"], crypto::encode_library_key(&k));
    assert_eq!(map["blood_key_qr"], crypto::encode_key_qr(&k));
    assert_eq!(map["blood_sha256_hex"], crypto::sha256_hex(b"abc"));
    assert_eq!(map["blood_hmac_hex"], crypto::hmac_sha256_hex(&k, b"message"));
    assert_eq!(map["blood_blob_id_hex"], crypto::blob_id(&k, JPEG));

    let blob = BASE64.decode(&map["blood_blob_b64"]).unwrap();
    let opened = crypto::open_sealed(&k, &blob, BLOB_ID.as_bytes()).unwrap();
    assert_eq!(opened, JPEG);

    let doc = BASE64.decode(&map["blood_doc_body_b64"]).unwrap();
    let opened_doc = crypto::open_sealed(&k, &doc, b"doc-123|recipe").unwrap();
    assert_eq!(opened_doc, JSON);

    let wrapped = crypto::WrappedKey {
        alg: map["blood_wrap_alg"].clone(),
        salt: map["blood_wrap_salt"].clone(),
        m: map["blood_wrap_m"].parse().unwrap(),
        t: map["blood_wrap_t"].parse().unwrap(),
        p: map["blood_wrap_p"].parse().unwrap(),
        nonce: map["blood_wrap_nonce"].clone(),
        ct: map["blood_wrap_ct"].clone(),
    };
    let unwrapped = crypto::unwrap_key(&wrapped, PASSPHRASE).unwrap();
    assert_eq!(unwrapped, k);

    let wrong_blob = {
        let mut v = blob.clone();
        let last = v.len() - 1;
        v[last] ^= 1;
        v
    };
    assert!(crypto::open_sealed(&k, &wrong_blob, BLOB_ID.as_bytes()).is_err());

    println!("rust oracle verified {} Blood values", map.len());
}

fn bench() {
    use std::time::Instant;
    let k = key();
    let n: u32 = 5;
    let mut hash_total = std::time::Duration::ZERO;
    let mut last_phc = String::new();
    for _ in 0..n {
        let t = Instant::now();
        last_phc = hash_password(PASSPHRASE).unwrap();
        hash_total += t.elapsed();
    }
    let t = Instant::now();
    let mut ok = true;
    for _ in 0..n {
        ok &= verify_password(PASSPHRASE, &last_phc);
        ok &= !verify_password("wrong", &last_phc);
    }
    let verify_total = t.elapsed();
    assert!(ok);
    let t = Instant::now();
    let wrapped = crypto::wrap_key_with(&k, PASSPHRASE, crypto::WRAP_M, crypto::WRAP_T, crypto::WRAP_P).unwrap();
    let wrap_elapsed = t.elapsed();
    let t = Instant::now();
    let got = crypto::unwrap_key(&wrapped, PASSPHRASE).unwrap();
    let unwrap_elapsed = t.elapsed();
    assert_eq!(got, k);
    println!("rust hash_default ms/op {:.3}", hash_total.as_secs_f64() * 1000.0 / n as f64);
    println!("rust verify_default ms/op {:.3}", verify_total.as_secs_f64() * 1000.0 / (2 * n) as f64);
    println!("rust wrap_65536_3_1 ms {}", wrap_elapsed.as_secs_f64() * 1000.0);
    println!("rust unwrap_65536_3_1 ms {}", unwrap_elapsed.as_secs_f64() * 1000.0);
}

fn vm_hwm_kb() -> u64 {
    let text = fs::read_to_string("/proc/self/status").unwrap_or_default();
    for line in text.lines() {
        if let Some(rest) = line.strip_prefix("VmHWM:") {
            let digits: String = rest.chars().filter(|c| c.is_ascii_digit()).collect();
            return digits.parse().unwrap_or(0);
        }
    }
    0
}

fn mem_case(wrap: bool) {
    let k = key();
    if wrap {
        let wrapped = crypto::wrap_key_with(&k, PASSPHRASE, crypto::WRAP_M, crypto::WRAP_T, crypto::WRAP_P).unwrap();
        assert_eq!(crypto::unwrap_key(&wrapped, PASSPHRASE).unwrap(), k);
    } else {
        let phc = hash_password(PASSPHRASE).unwrap();
        assert!(verify_password(PASSPHRASE, &phc));
    }
    println!("rust VmHWM_kB\t{}", vm_hwm_kb());
}

fn main() {
    let args: Vec<String> = env::args().collect();
    match args.get(1).map(String::as_str) {
        Some("fixtures") => emit_fixtures(),
        Some("bench") => bench(),
        Some("mem-default") => mem_case(false),
        Some("mem-wrap") => mem_case(true),
        Some("verify-blood") => {
            let path = args.get(2).expect("path");
            verify_blood(path);
        }
        _ => {
            eprintln!("usage: s3-rust-oracle fixtures | verify-blood FILE");
            std::process::exit(2);
        }
    }
}
