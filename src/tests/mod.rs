mod ai;
mod auth;
mod chart;
mod chat;
mod cloud_sync;
mod config;
mod display;
mod folders;
mod groups;
mod htmx;
mod mail;
mod media;
mod model_updates;
mod moments;
mod notes;
mod onboarding;
mod recipes;
mod recovery;
mod scale;
mod search;
mod settings;
mod sync;
mod thumbs;
mod transfer;

use crate::AppState;
use sqlx::{
    SqlitePool,
    sqlite::{SqliteConnectOptions, SqlitePoolOptions},
};
use std::sync::Arc;

/// A fresh in-memory database on one connection, every migration applied.
pub(crate) async fn memory_db() -> SqlitePool {
    let db = SqlitePoolOptions::new()
        .max_connections(1)
        .connect_with(
            SqliteConnectOptions::new()
                .in_memory(true)
                .foreign_keys(true),
        )
        .await
        .unwrap();
    sqlx::migrate!().run(&db).await.unwrap();
    db
}

/// The state handlers run against in tests: no AI helpers, no embedding
/// sidecar, mail off, and empty in-memory maps.
pub(crate) fn test_state(db: SqlitePool) -> Arc<AppState> {
    test_state_with_mail(db, crate::mail::Mail::default())
}

/// `test_state` with the given mail setup.
pub(crate) fn test_state_with_mail(db: SqlitePool, mail: crate::mail::Mail) -> Arc<AppState> {
    test_state_with_cloud(db, mail, None)
}

/// `test_state` with a cloud hub URL configured.
pub(crate) fn test_state_with_cloud(
    db: SqlitePool,
    mail: crate::mail::Mail,
    cloud_url: Option<String>,
) -> Arc<AppState> {
    Arc::new(AppState {
        db,
        model: String::new(),
        pi_worker_path: String::new(),
        auth_script_path: String::new(),
        claude_auth_script_path: String::new(),
        search_grounding: false,
        codex_flows: Default::default(),
        claude_flows: Default::default(),
        model_catalogue: Default::default(),
        media_debug_runs: Default::default(),
        thumbnail_jobs: Default::default(),
        moment_jobs: Default::default(),
        embedder: None,
        rate_limits: Default::default(),
        mail,
        cloud_sync: Arc::new(crate::cloud_sync::CloudSync::new(cloud_url)),
    })
}

pub(crate) fn user(id: &str) -> crate::AuthUser {
    crate::AuthUser { id: id.into() }
}

/// A response's body as text.
pub(crate) async fn body_text(response: axum::response::Response) -> String {
    let bytes = axum::body::to_bytes(response.into_body(), usize::MAX)
        .await
        .unwrap();
    String::from_utf8(bytes.to_vec()).unwrap()
}

/// A valid 8×8 red PNG.
pub(crate) fn sample_png() -> Vec<u8> {
    use base64::Engine as _;
    base64::engine::general_purpose::STANDARD
        .decode("iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAACXBIWXMAAAABAAAAAQBPJcTWAAAAEklEQVR4nGP4y8CAFWEXHbQSAPZwP0G2GkFNAAAAAElFTkSuQmCC")
        .unwrap()
}

/// A valid 8×8 red JPEG.
pub(crate) fn sample_jpeg() -> Vec<u8> {
    use base64::Engine as _;
    base64::engine::general_purpose::STANDARD
        .decode("/9j/4AAQSkZJRgABAgAAAQABAAD//gAPTGF2YzYxLjMuMTAwAP/bAEMACAQEBAQEBQUFBQUFBgYGBgYGBgYGBgYGBgcHBwgICAcHBwYGBwcICAgICQkJCAgICAkJCgoKDAwLCw4ODhERFP/EAEwAAQEAAAAAAAAAAAAAAAAAAAAGAQEBAAAAAAAAAAAAAAAAAAAGBxABAAAAAAAAAAAAAAAAAAAAABEBAAAAAAAAAAAAAAAAAAAAAP/AABEIAAgACAMBIgACEQADEQD/2gAMAwEAAhEDEQA/AIsAUX9//9k=")
        .unwrap()
}

/// A valid sample image made by the test image's ffmpeg, or None when this
/// ffmpeg lacks that encoder (or ffmpeg is not installed).
pub(crate) fn ffmpeg_image(extension: &str) -> Option<Vec<u8>> {
    let path = std::env::temp_dir().join(format!(
        "kindle-image-test-{}.{}",
        uuid::Uuid::new_v4(),
        extension
    ));
    let mut command = std::process::Command::new("ffmpeg");
    command.args([
        "-v",
        "error",
        "-f",
        "lavfi",
        "-i",
        "color=c=red:s=16x16",
        "-frames:v",
        "1",
        "-y",
    ]);
    if extension == "heic" {
        command.args(["-c:v", "libx265", "-f", "mp4", "-brand", "heic"]);
    }
    command.arg(&path);
    let output = command.output().ok()?;
    let bytes = if output.status.success() {
        std::fs::read(&path).ok()
    } else {
        None
    };
    let _ = std::fs::remove_file(&path);
    bytes
}

/// A temporary path for a local "secret" image referenced by a malicious
/// playlist or concat list.
pub(crate) fn secret_image(contents: &[u8]) -> std::path::PathBuf {
    let path =
        std::env::temp_dir().join(format!("kindle-secret-image-{}.png", uuid::Uuid::new_v4()));
    std::fs::write(&path, contents).unwrap();
    path
}

/// Refused uploads whose text points ffmpeg at a local file.
pub(crate) fn malicious_images(secret: &std::path::Path) -> Vec<(&'static str, Vec<u8>)> {
    let target = secret.display();
    let playlist = format!(
        "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5.0,\nfile://{target}\n#EXT-X-ENDLIST\n"
    )
    .into_bytes();
    let concat = format!("ffconcat version 1.0\nfile '{target}'\n").into_bytes();
    let svg = format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"file://{target}\"/></svg>"
    )
    .into_bytes();
    let text = b"just some text, not an image".to_vec();
    let mut mixed = b"\xff\xd8\xff\xe0".to_vec();
    mixed.extend_from_slice(&playlist);
    vec![
        ("playlist", playlist),
        ("concat", concat),
        ("svg", svg),
        ("text", text),
        ("mixed", mixed),
    ]
}
