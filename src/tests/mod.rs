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
    ffmpeg_image_with_color(extension, "red")
}

pub(crate) fn ffmpeg_image_with_color(extension: &str, color: &str) -> Option<Vec<u8>> {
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
        &format!("color=c={color}:s=16x16"),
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

/// A short blue MPEG-TS video, for a secret file a malicious playlist points
/// at. None when ffmpeg lacks the mpeg2 video encoder.
pub(crate) fn ffmpeg_secret_video() -> Option<Vec<u8>> {
    let path =
        std::env::temp_dir().join(format!("kindle-secret-video-{}.ts", uuid::Uuid::new_v4()));
    let output = std::process::Command::new("ffmpeg")
        .args([
            "-v",
            "error",
            "-f",
            "lavfi",
            "-i",
            "color=c=blue:s=16x16:d=1",
            "-c:v",
            "mpeg2video",
            "-f",
            "mpegts",
            "-y",
        ])
        .arg(&path)
        .output()
        .ok()?;
    let bytes = if output.status.success() {
        std::fs::read(&path).ok()
    } else {
        None
    };
    let _ = std::fs::remove_file(&path);
    bytes
}

pub(crate) fn temp_secret_path(extension: &str) -> std::path::PathBuf {
    std::env::temp_dir().join(format!(
        "kindle-secret-{}.{}",
        uuid::Uuid::new_v4(),
        extension
    ))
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
    vec![
        ("playlist", playlist),
        ("concat", concat),
        ("svg", svg),
        ("text", text),
    ]
}

/// A valid JPEG with an HLS playlist pointing at `secret` behind it.
pub(crate) fn mixed_image_with_playlist(secret: &std::path::Path) -> Vec<u8> {
    let mut mixed = sample_jpeg();
    mixed.extend_from_slice(
        format!(
            "\n#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5.0,\nfile://{}\n#EXT-X-ENDLIST\n",
            secret.display()
        )
        .as_bytes(),
    );
    mixed
}

/// Real-world photo files that carry bytes past their image end marker, or
/// lack an end marker, and still decode today.
pub(crate) fn edge_images() -> Vec<(&'static str, Vec<u8>)> {
    let jpeg = sample_jpeg();
    let mut jpeg_mp4 = jpeg.clone();
    jpeg_mp4.extend_from_slice(b"\0\0\0\x18ftypmp42\0\0\0\0mp42isom\0\0\0\x08free");
    let mut jpeg_second = jpeg.clone();
    jpeg_second.extend_from_slice(&jpeg);
    let mut jpeg_zero = jpeg.clone();
    jpeg_zero.extend_from_slice(&[0u8; 128]);
    let jpeg_noeoi = jpeg[..jpeg.len() - 2].to_vec();
    let mut png = sample_png();
    png.extend_from_slice(b"\n#EXTM3U\ntrailing padding\n");
    let mut webp = ffmpeg_image("webp").expect("ffmpeg should make a WebP sample");
    webp.extend_from_slice(b"\n#EXTM3U\ntrailing padding\n");
    let mut gif = ffmpeg_image("gif").expect("ffmpeg should make a GIF sample");
    gif.extend_from_slice(b"\n#EXTM3U\ntrailing padding\n");
    vec![
        ("jpeg_mp4", jpeg_mp4),
        ("jpeg_second", jpeg_second),
        ("jpeg_zero", jpeg_zero),
        ("jpeg_noeoi", jpeg_noeoi),
        ("png_trailing", png),
        ("webp_trailing", webp),
        ("gif_trailing", gif),
    ]
}
