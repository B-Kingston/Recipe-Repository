use crate::ai::chat_library_log;
use crate::chat::{chat_library, keep_answer, library_summary};
use crate::htmx::Flash;
use crate::notes::{
    About, add_note, delete_note, note_photo, parse_about, return_target, update_note,
};
use crate::recipes::{
    chat_notes, recipe_notes, recipe_page, recipe_versions, start_chat_turn, view_version,
};
use crate::{AppError, AppState, ChatDrawerForm, NoteForm, RecipeQuery, stamp};
use axum::{
    Form,
    body::Body,
    extract::{FromRequest, Multipart, Path, Query, State},
    http::{HeaderMap, Request, StatusCode, header},
};
use sqlx::SqlitePool;
use std::sync::Arc;

/// An 8×8 red PNG, which ffmpeg (installed in the test image) converts to a
/// JPEG.
fn photo() -> Vec<u8> {
    super::sample_png()
}

/// JPEG-shaped, but not an image ffmpeg can decode.
const UNDECODABLE_JPEG: &[u8] = &[0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3, 4];

fn is_jpeg(bytes: &[u8]) -> bool {
    bytes.starts_with(&[0xFF, 0xD8, 0xFF])
}

/// Two accounts, each with one recipe: u1 owns "r", u2 owns "r2". "r" has
/// no version history yet.
async fn database() -> SqlitePool {
    let db = super::memory_db().await;
    let now = stamp();
    sqlx::query(
        "INSERT INTO recipes(id,title,user_id,created_at,updated_at)
         VALUES('r','Shakshuka','u1',?1,?1),('r2','Dal','u2',?1,?1)",
    )
    .bind(&now)
    .execute(&db)
    .await
    .unwrap();
    db
}

use super::test_state as state;

use super::user;

/// The add-note form as a browser posts it.
async fn multipart(fields: &[(&str, &str)], photo: Option<&[u8]>) -> Multipart {
    let boundary = "noteboundary";
    let mut body = Vec::new();
    for (name, value) in fields {
        body.extend_from_slice(
            format!(
                "--{boundary}\r\nContent-Disposition: form-data; name=\"{name}\"\r\n\r\n{value}\r\n"
            )
            .as_bytes(),
        );
    }
    if let Some(photo) = photo {
        body.extend_from_slice(
            format!("--{boundary}\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"dish.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
                .as_bytes(),
        );
        body.extend_from_slice(photo);
        body.extend_from_slice(b"\r\n");
    }
    body.extend_from_slice(format!("--{boundary}--\r\n").as_bytes());
    let request = Request::builder()
        .method("POST")
        .header(
            header::CONTENT_TYPE,
            format!("multipart/form-data; boundary={boundary}"),
        )
        .body(Body::from(body))
        .unwrap();
    Multipart::from_request(request, &()).await.unwrap()
}

async fn add(
    s: &Arc<AppState>,
    user_id: &str,
    recipe_id: &str,
    fields: &[(&str, &str)],
    photo: Option<&[u8]>,
) -> crate::Result<axum::response::Response> {
    add_note(
        State(s.clone()),
        user(user_id),
        Path(recipe_id.into()),
        multipart(fields, photo).await,
    )
    .await
}

fn no_query() -> RecipeQuery {
    RecipeQuery {
        edit: None,
        edit_meta: None,
        view: None,
        step: None,
        serves: None,
    }
}

async fn page(s: &Arc<AppState>, user_id: &str, recipe_id: &str) -> String {
    recipe_page(
        State(s.clone()),
        user(user_id),
        Path(recipe_id.into()),
        Query(no_query()),
        Flash::default(),
    )
    .await
    .unwrap()
    .0
}

async fn note_rows(
    db: &SqlitePool,
    user_id: &str,
    recipe_id: &str,
) -> Vec<(Option<i64>, String, bool)> {
    recipe_notes(db, user_id, recipe_id)
        .await
        .unwrap()
        .into_iter()
        .map(|note| (note.version, note.body, note.has_photo))
        .collect()
}

#[tokio::test]
async fn a_note_goes_to_the_whole_recipe_by_default() {
    let db = database().await;
    let s = state(db.clone());
    let response = add(
        &s,
        "u1",
        "r",
        &[
            ("body", "  Too salty with a whole stock cube.  "),
            ("about", ""),
            ("back", "/recipes/r"),
        ],
        None,
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(response.headers()["location"], "/recipes/r#notes");
    assert_eq!(
        note_rows(&db, "u1", "r").await,
        vec![(None, "Too salty with a whole stock cube.".into(), false)]
    );
    let html = page(&s, "u1", "r").await;
    assert!(html.contains("id=\"notes\""));
    assert!(html.contains("Too salty with a whole stock cube."));
    assert!(html.contains("Whole recipe"));
}

#[tokio::test]
async fn pointing_at_this_version_starts_the_history_and_shows_on_the_version_page() {
    let db = database().await;
    let s = state(db.clone());
    add(
        &s,
        "u1",
        "r",
        &[("body", "Crust soggy at 200C"), ("about", "current")],
        None,
    )
    .await
    .unwrap();
    let versions = recipe_versions(&db, "u1", "r").await.unwrap();
    assert_eq!(versions.len(), 1, "the recipe's first version is recorded");
    assert_eq!(versions[0].label, "Original recipe");
    assert_eq!(note_rows(&db, "u1", "r").await[0].0, Some(1));

    let html = page(&s, "u1", "r").await;
    assert!(html.contains("href=\"/recipes/r/versions/1\">About v1 · Original recipe</a>"));
    let version_page = view_version(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), 1)),
        Flash::default(),
    )
    .await
    .unwrap()
    .0;
    assert!(version_page.contains("Notes about this version"));
    assert!(version_page.contains("Crust soggy at 200C"));
    assert!(
        version_page.contains("name=\"about\" value=\"1\""),
        "new notes there are about v1"
    );
}

#[tokio::test]
async fn a_note_needs_text_or_a_photo_and_a_real_version() {
    let db = database().await;
    let s = state(db.clone());
    let empty = add(&s, "u1", "r", &[("body", "   "), ("about", "")], None).await;
    assert!(matches!(empty, Err(AppError::BadRequest(_))));
    let missing = add(&s, "u1", "r", &[("body", "Hi"), ("about", "7")], None).await;
    assert!(matches!(missing, Err(AppError::BadRequest(_))));
    let long = "x".repeat(crate::notes::MAX_NOTE_CHARS + 1);
    let too_long = add(&s, "u1", "r", &[("body", &long), ("about", "")], None).await;
    assert!(matches!(too_long, Err(AppError::BadRequest(_))));
    assert!(note_rows(&db, "u1", "r").await.is_empty());

    // A photo alone is a note.
    add(
        &s,
        "u1",
        "r",
        &[("body", ""), ("about", "")],
        Some(&photo()),
    )
    .await
    .unwrap();
    assert_eq!(
        note_rows(&db, "u1", "r").await,
        vec![(None, String::new(), true)]
    );
}

#[tokio::test]
async fn a_photo_ffmpeg_cannot_convert_is_refused_not_stored_raw() {
    let db = database().await;
    let s = state(db.clone());
    let refused = add(
        &s,
        "u1",
        "r",
        &[("body", "Crisp edges"), ("about", "")],
        Some(UNDECODABLE_JPEG),
    )
    .await;
    assert!(matches!(refused, Err(AppError::BadRequest(_))));
    assert!(note_rows(&db, "u1", "r").await.is_empty());

    // What is stored is ffmpeg's JPEG, never the upload itself.
    let upload = photo();
    add(&s, "u1", "r", &[("body", ""), ("about", "")], Some(&upload))
        .await
        .unwrap();
    let stored = chat_notes(&db, "u1", "r", 1).await.unwrap()[0]
        .photo_jpeg
        .clone()
        .unwrap();
    assert!(is_jpeg(&stored));
    assert_ne!(stored, upload);
}

#[tokio::test]
async fn notes_and_their_photos_are_private_to_the_account() {
    let db = database().await;
    let s = state(db.clone());
    add(
        &s,
        "u1",
        "r",
        &[("body", "Family loved it"), ("about", "")],
        Some(&photo()),
    )
    .await
    .unwrap();
    let id = recipe_notes(&db, "u1", "r").await.unwrap()[0].id.clone();

    let served = note_photo(State(s.clone()), user("u1"), Path(("r".into(), id.clone())))
        .await
        .unwrap();
    let bytes = axum::body::to_bytes(served.into_body(), 1 << 20)
        .await
        .unwrap();
    assert!(is_jpeg(&bytes));

    let stranger = note_photo(State(s.clone()), user("u2"), Path(("r".into(), id.clone()))).await;
    assert!(matches!(stranger, Err(AppError::NotFound)));
    let added = add(&s, "u2", "r", &[("body", "Mine now"), ("about", "")], None).await;
    assert!(matches!(added, Err(AppError::NotFound)));
    let deleted = delete_note(
        State(s.clone()),
        user("u2"),
        Path(("r".into(), id.clone())),
        Form(NoteForm {
            body: String::new(),
            about: String::new(),
            back: String::new(),
        }),
    )
    .await;
    assert!(matches!(deleted, Err(AppError::NotFound)));
    // A note id from another recipe is not found under this one either.
    let elsewhere = note_photo(State(s.clone()), user("u2"), Path(("r2".into(), id))).await;
    assert!(matches!(elsewhere, Err(AppError::NotFound)));
    assert!(!page(&s, "u2", "r2").await.contains("Family loved it"));
    assert_eq!(note_rows(&db, "u1", "r").await.len(), 1);
}

#[tokio::test]
async fn editing_a_note_repoints_it_and_keeps_a_deleted_version() {
    let db = database().await;
    let s = state(db.clone());
    add(
        &s,
        "u1",
        "r",
        &[("body", "First go"), ("about", "current")],
        None,
    )
    .await
    .unwrap();
    let id = recipe_notes(&db, "u1", "r").await.unwrap()[0].id.clone();
    // Version 1 goes away; the note still names it, and saving keeps it.
    sqlx::query("DELETE FROM recipe_versions WHERE recipe_id='r' AND version=1")
        .execute(&db)
        .await
        .unwrap();
    assert!(page(&s, "u1", "r").await.contains("About v1 (deleted)"));
    let form = |body: &str, about: &str| {
        Form(NoteForm {
            body: body.into(),
            about: about.into(),
            back: "/recipes/r/versions/1".into(),
        })
    };
    let response = update_note(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), id.clone())),
        form("First go, edited", "1"),
    )
    .await
    .unwrap();
    assert_eq!(
        response.headers()["location"],
        "/recipes/r/versions/1#notes"
    );
    assert_eq!(
        note_rows(&db, "u1", "r").await,
        vec![(Some(1), "First go, edited".into(), false)]
    );
    // Other missing versions are still refused, and text cannot be emptied
    // on a note with no photo.
    let refused = update_note(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), id.clone())),
        form("x", "9"),
    )
    .await;
    assert!(matches!(refused, Err(AppError::BadRequest(_))));
    let emptied = update_note(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), id.clone())),
        form("", ""),
    )
    .await;
    assert!(matches!(emptied, Err(AppError::BadRequest(_))));
    update_note(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), id.clone())),
        form("Whole thing", ""),
    )
    .await
    .unwrap();
    assert_eq!(note_rows(&db, "u1", "r").await[0].0, None);

    delete_note(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), id)),
        form("", ""),
    )
    .await
    .unwrap();
    assert!(note_rows(&db, "u1", "r").await.is_empty());
}

#[tokio::test]
async fn editing_a_note_about_the_newest_version_keeps_that_version() {
    let db = database().await;
    let s = state(db.clone());
    add(
        &s,
        "u1",
        "r",
        &[("body", "Crust soggy"), ("about", "current")],
        None,
    )
    .await
    .unwrap();
    let id = recipe_notes(&db, "u1", "r").await.unwrap()[0].id.clone();
    let html = page(&s, "u1", "r").await;
    assert!(
        html.contains("<option value=\"1\" selected>This version (v1 · Original recipe)</option>"),
        "the note's own version is sent by number: {html}"
    );
    assert!(
        html.contains("<option value=\"current\">This version (v1 · Original recipe)</option>"),
        "a new note still follows the recipe"
    );

    // A version saved in another tab before the edit is sent leaves the note
    // where it was.
    sqlx::query(
        "INSERT INTO recipe_versions(id,recipe_id,version,label,snapshot,created_at)
         VALUES('v2','r',2,'Less salt','{}',?)",
    )
    .bind(stamp())
    .execute(&db)
    .await
    .unwrap();
    update_note(
        State(s.clone()),
        user("u1"),
        Path(("r".into(), id)),
        Form(NoteForm {
            body: "Crust soggy at 200C".into(),
            about: "1".into(),
            back: "/recipes/r".into(),
        }),
    )
    .await
    .unwrap();
    assert_eq!(
        note_rows(&db, "u1", "r").await,
        vec![(Some(1), "Crust soggy at 200C".into(), false)]
    );
}

#[tokio::test]
async fn a_chat_answer_can_be_kept_as_a_note_once() {
    let db = database().await;
    let s = state(db.clone());
    let answer = start_chat_turn(&db, "u1", "r", "It came out too salty")
        .await
        .unwrap()
        .unwrap();
    sqlx::query("UPDATE recipe_chat_messages SET status='done',content='Next time: halve the stock cube.' WHERE id=?")
        .bind(&answer)
        .execute(&db)
        .await
        .unwrap();
    let form = || {
        Form(ChatDrawerForm {
            open: String::new(),
            back: "/recipes/r".into(),
        })
    };
    let keep = || {
        keep_answer(
            State(s.clone()),
            user("u1"),
            HeaderMap::new(),
            Path(("r".into(), answer.clone())),
            form(),
        )
    };
    // Twice at once (two tabs), then once more.
    let (first, second) = tokio::join!(keep(), keep());
    for response in [first.unwrap(), second.unwrap(), keep().await.unwrap()] {
        assert_eq!(response.headers()["location"], "/recipes/r#recipe-chat");
    }
    assert_eq!(
        note_rows(&db, "u1", "r").await,
        vec![(None, "Next time: halve the stock cube.".into(), false)]
    );
    sqlx::query("INSERT INTO app_settings(user_id,key,value,updated_at) VALUES('u1','recipe_chat_drawer','on',?)")
        .bind(stamp())
        .execute(&db)
        .await
        .unwrap();
    let html = page(&s, "u1", "r").await;
    assert!(html.contains("Kept in notes"));
    assert!(html.contains("From the chat"));
    // The notice shows once, in the drawer where Keep was clicked.
    let html = recipe_page(
        State(s.clone()),
        user("u1"),
        Path("r".into()),
        Query(no_query()),
        Flash("note_kept".into()),
    )
    .await
    .unwrap()
    .0;
    assert_eq!(html.matches("Kept in this recipe").count(), 1, "{html}");

    // An answer longer than a note is cut, and says so.
    let long = "word ".repeat(1500);
    sqlx::query("UPDATE recipe_chat_messages SET content=? WHERE id=?")
        .bind(&long)
        .bind(&answer)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM recipe_notes")
        .execute(&db)
        .await
        .unwrap();
    keep().await.unwrap();
    let kept = &note_rows(&db, "u1", "r").await[0].1;
    assert_eq!(kept.chars().count(), crate::notes::MAX_NOTE_CHARS);
    assert!(kept.ends_with('…'), "{kept}");

    let stranger = keep_answer(
        State(s.clone()),
        user("u2"),
        HeaderMap::new(),
        Path(("r".into(), answer)),
        form(),
    )
    .await;
    assert!(matches!(stranger, Err(AppError::NotFound)));
}

#[tokio::test]
async fn the_chat_library_carries_notes_photos_and_versions_but_logs_no_photos() {
    let db = database().await;
    let s = state(db.clone());
    add(
        &s,
        "u1",
        "r",
        &[("body", "Original was bland"), ("about", "current")],
        Some(&photo()),
    )
    .await
    .unwrap();
    add(
        &s,
        "u1",
        "r",
        &[("body", "Try more cumin"), ("about", "")],
        None,
    )
    .await
    .unwrap();
    let notes = chat_notes(&db, "u1", "r", 40).await.unwrap();
    let versions = recipe_versions(&db, "u1", "r").await.unwrap();
    let library = chat_library(&s, &user("u1"), "r", &notes, &versions)
        .await
        .unwrap();

    assert_eq!(library["currentVersion"], 1);
    assert_eq!(
        library["notes"][0]["text"], "Try more cumin",
        "newest first"
    );
    assert_eq!(library["notes"][0]["version"], serde_json::Value::Null);
    assert_eq!(library["notes"][1]["version"], 1);
    assert_eq!(library["notes"][1]["hasPhoto"], true);
    let sent = library["notes"][1]["photo"].as_str().unwrap();
    use base64::Engine;
    assert_eq!(
        base64::engine::general_purpose::STANDARD
            .decode(sent)
            .unwrap(),
        notes[1].photo_jpeg.clone().unwrap()
    );
    assert_eq!(library["versions"][0]["label"], "Original recipe");
    assert_eq!(library["versions"][0]["recipe"]["title"], "Shakshuka");

    let logged = chat_library_log(&library).to_string();
    assert!(logged.contains("Original was bland"));
    assert!(logged.contains("\"photoSent\":true"));
    assert!(!logged.contains(sent), "photo bytes never reach the log");

    assert_eq!(
        library_summary(&notes, &versions),
        "The cook has kept 2 notes on this recipe, 1 with a photo. The recipe has 1 saved version; the current recipe is version 1."
    );
    assert_eq!(
        library_summary(&[], &[]),
        "The cook has not kept any notes on this recipe yet. The recipe has no saved versions yet."
    );
    // The chat reads at most 40 notes, so a full list may have more behind it.
    let full = vec![notes[0].clone(); 40];
    assert!(
        library_summary(&full, &versions)
            .starts_with("The cook has kept 40 or more notes on this recipe."),
        "{}",
        library_summary(&full, &versions)
    );
}

#[test]
fn about_values_and_return_targets_are_checked() {
    assert_eq!(parse_about("").unwrap(), About::Recipe);
    assert_eq!(parse_about("current").unwrap(), About::Current);
    assert_eq!(parse_about(" 3 ").unwrap(), About::Version(3));
    for bad in ["0", "-1", "v3", "latest"] {
        assert!(parse_about(bad).is_err(), "{bad}");
    }
    assert_eq!(return_target("r", "/recipes/r"), "/recipes/r");
    // The recipe page keeps its servings.
    assert_eq!(
        return_target("r", "/recipes/r?serves=2"),
        "/recipes/r?serves=2"
    );
    assert_eq!(
        return_target("r", "/recipes/r/versions/12"),
        "/recipes/r/versions/12"
    );
    for outside in [
        "/recipes/r/versions/",
        "/recipes/r/versions/1x",
        "/recipes/r/versions/1?x=1",
        "/recipes/r2",
        "/recipes/r#x",
        "//x",
    ] {
        assert_eq!(return_target("r", outside), "/recipes/r", "{outside}");
    }
}

#[tokio::test]
async fn every_accepted_image_format_converts_to_jpeg() {
    for (extension, optional) in [
        ("jpg", false),
        ("png", false),
        ("webp", false),
        ("gif", false),
        ("avif", true),
        ("heic", true),
    ] {
        let sample = match super::ffmpeg_image(extension) {
            Some(sample) => sample,
            None if optional => continue,
            None => panic!("ffmpeg could not make a {extension} sample"),
        };
        assert!(
            crate::recipes::detect_image_format(&sample).is_some(),
            "{extension}"
        );
        for (filter, keep_raw_jpeg) in [
            (crate::recipes::NOTE_PHOTO_FILTER, false),
            (crate::recipes::DISH_PHOTO_FILTER, true),
        ] {
            let converted = crate::recipes::normalize_upload_jpeg(&sample, filter, keep_raw_jpeg)
                .await
                .unwrap();
            assert!(is_jpeg(&converted), "{extension}");
        }
    }
}

#[tokio::test]
async fn malicious_photos_are_refused_with_a_plain_message() {
    let db = database().await;
    let s = state(db.clone());
    let secret = super::secret_image(&super::sample_png());
    let cases = super::malicious_images(&secret);
    for (name, bytes) in &cases {
        for (filter, keep_raw_jpeg) in [
            (crate::recipes::NOTE_PHOTO_FILTER, false),
            (crate::recipes::DISH_PHOTO_FILTER, true),
        ] {
            let refused = crate::recipes::normalize_upload_jpeg(bytes, filter, keep_raw_jpeg)
                .await
                .unwrap_err();
            match refused {
                AppError::BadRequest(message) => {
                    assert_eq!(message, crate::recipes::PHOTO_REFUSED, "{name}")
                }
                other => panic!("{name}: unexpected error {other:?}"),
            }
        }
    }
    for (name, bytes) in &cases {
        let refused = add(
            &s,
            "u1",
            "r",
            &[("body", "Bad photo"), ("about", "")],
            Some(bytes),
        )
        .await;
        match refused {
            Err(AppError::BadRequest(message)) => {
                assert_eq!(message, crate::recipes::PHOTO_REFUSED, "{name}")
            }
            other => panic!("{name}: unexpected result {other:?}"),
        }
    }
    assert!(note_rows(&db, "u1", "r").await.is_empty());
    let _ = std::fs::remove_file(secret);
}

#[tokio::test]
async fn images_with_trailing_bytes_or_no_end_marker_are_accepted_by_notes() {
    let db = database().await;
    let s = state(db.clone());
    let cases = super::edge_images();
    for (name, bytes) in &cases {
        add(&s, "u1", "r", &[("body", name), ("about", "")], Some(bytes))
            .await
            .unwrap_or_else(|error| panic!("{name}: {error:?}"));
    }
    let rows = note_rows(&db, "u1", "r").await;
    assert_eq!(rows.len(), cases.len());
    assert!(rows.iter().all(|(_, _, has_photo)| *has_photo));
}

#[tokio::test]
async fn mixed_image_with_playlist_reads_only_the_image() {
    let secret_bytes = super::ffmpeg_secret_video().expect("ffmpeg should make a secret video");
    let secret = super::temp_secret_path("ts");
    std::fs::write(&secret, &secret_bytes).unwrap();
    let old = std::time::SystemTime::UNIX_EPOCH + std::time::Duration::from_secs(946_684_800);
    let file = std::fs::File::options().write(true).open(&secret).unwrap();
    file.set_times(std::fs::FileTimes::new().set_accessed(old))
        .unwrap();
    drop(file);

    let mixed = super::mixed_image_with_playlist(&secret);
    let image_only = crate::recipes::normalize_upload_jpeg(
        &super::sample_jpeg(),
        crate::recipes::NOTE_PHOTO_FILTER,
        false,
    )
    .await
    .unwrap();
    let converted =
        crate::recipes::normalize_upload_jpeg(&mixed, crate::recipes::NOTE_PHOTO_FILTER, false)
            .await
            .unwrap();
    assert!(is_jpeg(&converted));
    assert_eq!(converted, image_only, "the frame came from the image only");
    assert_eq!(
        std::fs::metadata(&secret).unwrap().accessed().unwrap(),
        old,
        "the playlist's secret file was never opened"
    );

    let db = database().await;
    let s = state(db.clone());
    add(
        &s,
        "u1",
        "r",
        &[("body", "Mixed"), ("about", "")],
        Some(&mixed),
    )
    .await
    .unwrap();
    assert_eq!(note_rows(&db, "u1", "r").await.len(), 1u64 as usize);
    assert_eq!(std::fs::metadata(&secret).unwrap().accessed().unwrap(), old);
    let _ = std::fs::remove_file(secret);
}
