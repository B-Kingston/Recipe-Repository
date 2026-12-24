use axum::{
    extract::{Path, State},
    http::header,
};
use sqlx::SqlitePool;

use super::{body_text, memory_db, test_state, user};
use crate::{AppError, transfer};

async fn seed_user(db: &SqlitePool, id: &str) {
    sqlx::query("INSERT INTO users(id,username,password_hash,created_at) VALUES(?,?,'',?)")
        .bind(id)
        .bind(id)
        .bind("2026-01-01T00:00:00+00:00")
        .execute(db)
        .await
        .unwrap();
}

const SHAKSHUKA: &str = r#"{"format":"recipe-repository","version":1,"recipes":[{"title":"Shakshuka","plateName":"Skillet eggs","servings":4,"servingChoices":[1,2,4,6,8],"prepMinutes":10,"cookMinutes":25,"folder":"breakfast","cuisine":"other","ingredients":[{"name":"eggs","quantity":"6","unit":"","optional":false}],"steps":[{"text":"Poach the eggs.","ingredients":["eggs"]}],"sources":[{"title":"Reel","url":"https://example.com/reel"}]}]}"#;

#[tokio::test]
async fn exported_file_reads_back_to_the_same_recipe() {
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    let state = test_state(db.clone());
    let entries = transfer::read(SHAKSHUKA).unwrap();
    transfer::save(&db, "ann", &entries).await.unwrap();
    let id: String = sqlx::query_scalar("SELECT id FROM recipes WHERE user_id='ann'")
        .fetch_one(&db)
        .await
        .unwrap();

    let response = transfer::export_recipe(State(state), user("ann"), Path(id))
        .await
        .unwrap();
    assert_eq!(
        response.headers()[header::CONTENT_DISPOSITION],
        "attachment; filename=\"shakshuka.json\""
    );
    let exported = body_text(response).await;

    let again = transfer::read(&exported).unwrap();
    assert_eq!(again.len(), 1);
    let recipe = &again[0];
    assert_eq!(recipe.title, "Shakshuka");
    assert_eq!(recipe.plate_name, "Skillet eggs");
    assert_eq!(
        (recipe.servings, recipe.prep_minutes, recipe.cook_minutes),
        (Some(4), Some(10), Some(25))
    );
    assert_eq!(recipe.serving_choices, vec![1, 2, 4, 6, 8]);
    assert_eq!(
        (recipe.folder.as_str(), recipe.cuisine.as_str()),
        ("breakfast", "other")
    );
    assert_eq!(recipe.ingredients[0].name, "eggs");
    assert_eq!(recipe.steps[0].ingredients, vec!["eggs".to_string()]);
    assert_eq!(recipe.sources[0].url, "https://example.com/reel");
}

#[tokio::test]
async fn export_refuses_another_accounts_recipe() {
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    seed_user(&db, "bob").await;
    let state = test_state(db.clone());
    let entries = transfer::read(SHAKSHUKA).unwrap();
    transfer::save(&db, "ann", &entries).await.unwrap();
    let id: String = sqlx::query_scalar("SELECT id FROM recipes WHERE user_id='ann'")
        .fetch_one(&db)
        .await
        .unwrap();

    let result = transfer::export_recipe(State(state), user("bob"), Path(id)).await;
    assert!(matches!(result, Err(AppError::NotFound)));
}

#[test]
fn one_bad_recipe_refuses_the_whole_file() {
    let input =
        r#"{"format":"recipe-repository","version":1,"recipes":[{"title":"Soup"},{"title":"  "}]}"#;
    assert_eq!(
        transfer::read(input).err(),
        Some(vec!["Recipe 2: the title is required.".to_string()])
    );
}

#[test]
fn other_versions_and_formats_are_refused() {
    let newer = r#"{"format":"recipe-repository","version":2,"recipes":[{"title":"A"}]}"#;
    assert_eq!(
        transfer::read(newer).err(),
        Some(vec![
            "This file is version 2; this app reads version 1.".to_string()
        ])
    );
    let other = r#"{"format":"other","version":1,"recipes":[{"title":"A"}]}"#;
    assert_eq!(
        transfer::read(other).err(),
        Some(vec![
            "This is not a Recipe Repository JSON file.".to_string()
        ])
    );
    let no_version = r#"{"format":"recipe-repository","recipes":[{"title":"A"}]}"#;
    assert_eq!(
        transfer::read(no_version).err(),
        Some(vec![
            "This file is version none; this app reads version 1.".to_string()
        ])
    );
}

#[test]
fn a_bare_list_and_an_object_without_the_envelope_are_refused() {
    let refused = vec!["This is not a Recipe Repository JSON file.".to_string()];
    assert_eq!(
        transfer::read(r#"[{"title":"A"},{"title":"B"}]"#).err(),
        Some(refused.clone())
    );
    assert_eq!(transfer::read(r#"{"title":"Soup"}"#).err(), Some(refused));
    assert_eq!(
        transfer::read(r#"{"format":"recipe-repository","version":1,"recipes":{"title":"A"}}"#)
            .err(),
        Some(vec!["The file has no \"recipes\" list.".to_string()])
    );
}

#[test]
fn an_empty_list_has_no_recipes() {
    assert_eq!(
        transfer::read(r#"{"format":"recipe-repository","version":1,"recipes":[]}"#).err(),
        Some(vec!["The file has no recipes.".to_string()])
    );
}

#[test]
fn a_source_that_is_not_a_web_link_refuses_the_file() {
    for url in [
        "javascript:alert(1)",
        "intent://x#Intent;end",
        " ",
        "ftp://x",
    ] {
        let input = format!(
            r#"{{"format":"recipe-repository","version":1,"recipes":[{{"title":"Soup","sources":[{{"title":"x","url":"{url}"}}]}}]}}"#
        );
        assert_eq!(
            transfer::read(&input).err(),
            Some(vec!["Recipe 1: source 1 is not a web link.".to_string()]),
            "{url}"
        );
    }
}

/// An 8×8 red PNG, which ffmpeg (installed in the test image) converts to a
/// JPEG.
fn photo_base64() -> String {
    use base64::Engine as _;
    base64::engine::general_purpose::STANDARD.encode(super::sample_png())
}

fn snapshot(title: &str) -> String {
    format!(
        r#"{{"schemaVersion":1,"title":"{title}","description":"","servings":null,"prepMinutes":null,"cookMinutes":null,"ingredients":[],"steps":[]}}"#
    )
}

/// A recipe entry with a dish photo, versions 1 and 4, a chat with an
/// answer carrying sources and a change divider, and three notes.
fn full_recipe() -> String {
    let photo = photo_base64();
    let (v1, v4) = (snapshot("Soup"), snapshot("Soup v4"));
    format!(
        r#"{{"title":"Soup","photo":"{photo}",
        "versions":[{{"version":1,"label":"Recipe created with AI","createdAt":"2026-12-01T09:00:00+00:00","snapshot":{v1}}},
                    {{"version":4,"label":"Chat: Less salt","createdAt":"2026-12-02T09:00:00+00:00","snapshot":{v4}}}],
        "chat":[{{"role":"user","content":"Less salt?","status":"done","createdAt":"2026-12-02T08:00:00+00:00"}},
                {{"role":"assistant","content":"Yes.","status":"done","changeLabel":"Less salt","changeState":"applied",
                  "sources":[{{"title":"Salt","url":"https://example.com/salt"}}],"createdAt":"2026-12-02T08:01:00+00:00"}},
                {{"role":"change","content":"Less salt","status":"done","createdAt":"2026-12-02T08:02:00+00:00"}}],
        "notes":[{{"version":null,"body":"Lovely.","createdAt":"2026-12-03T10:00:00+00:00","updatedAt":"2026-12-03T10:00:00+00:00"}},
                 {{"version":4,"body":"","photo":"{photo}","createdAt":"2026-12-03T11:00:00+00:00","updatedAt":"2026-12-03T11:00:00+00:00"}},
                 {{"version":5,"body":"Kept from chat.","chatMessage":1,"createdAt":"2026-12-03T12:00:00+00:00","updatedAt":"2026-12-03T12:00:00+00:00"}}]}}"#
    )
}

fn file(recipe: &str) -> String {
    format!(r#"{{"format":"recipe-repository","version":1,"recipes":[{recipe}]}}"#)
}

/// What the import route does: read, convert photos, save.
async fn import_text(db: &SqlitePool, user_id: &str, text: &str) -> Result<(), Vec<String>> {
    let mut entries = transfer::read(text)?;
    transfer::normalize_photos(&mut entries).await?;
    transfer::save(db, user_id, &entries).await.unwrap();
    Ok(())
}

async fn count(db: &SqlitePool, table: &str) -> i64 {
    sqlx::query_scalar(&format!("SELECT COUNT(*) FROM {table}"))
        .fetch_one(db)
        .await
        .unwrap()
}

#[tokio::test]
async fn photo_versions_chat_and_notes_round_trip_between_accounts() {
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    seed_user(&db, "bob").await;
    let state = test_state(db.clone());
    import_text(&db, "ann", &file(&full_recipe()))
        .await
        .unwrap();
    let id: String = sqlx::query_scalar("SELECT id FROM recipes WHERE user_id='ann'")
        .fetch_one(&db)
        .await
        .unwrap();

    let exported = body_text(
        transfer::export_recipe(State(state), user("ann"), Path(id))
            .await
            .unwrap(),
    )
    .await;
    import_text(&db, "bob", &exported).await.unwrap();

    let bob: String = sqlx::query_scalar("SELECT id FROM recipes WHERE user_id='bob'")
        .fetch_one(&db)
        .await
        .unwrap();
    let photo: Option<Vec<u8>> =
        sqlx::query_scalar("SELECT thumbnail_jpeg FROM recipes WHERE id=?")
            .bind(&bob)
            .fetch_one(&db)
            .await
            .unwrap();
    assert!(photo.unwrap().starts_with(&[0xFF, 0xD8, 0xFF]));

    let versions: Vec<(i64, String)> = sqlx::query_as(
        "SELECT version,label FROM recipe_versions WHERE recipe_id=? ORDER BY version",
    )
    .bind(&bob)
    .fetch_all(&db)
    .await
    .unwrap();
    assert_eq!(
        versions,
        vec![
            (1, "Recipe created with AI".to_string()),
            (4, "Chat: Less salt".to_string()),
            // Ann's own import travels as history; Bob's import goes on top.
            (5, "Imported from JSON".to_string()),
            (6, "Imported from JSON".to_string()),
        ]
    );
    let last: i64 =
        sqlx::query_scalar("SELECT last_version FROM recipe_version_counters WHERE recipe_id=?")
            .bind(&bob)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(last, 6);

    let chat: Vec<(String, String, String, String, String, String)> = sqlx::query_as(
        "SELECT id,role,change_state,proposal_json,proposal_base,sources_json
         FROM recipe_chat_messages WHERE recipe_id=? ORDER BY rowid",
    )
    .bind(&bob)
    .fetch_all(&db)
    .await
    .unwrap();
    let roles: Vec<&str> = chat.iter().map(|row| row.1.as_str()).collect();
    assert_eq!(roles, ["user", "assistant", "change"]);
    assert_eq!(chat[1].2, "applied");
    assert!(chat.iter().all(|row| row.3.is_empty() && row.4.is_empty()));
    assert!(chat[1].5.contains("https://example.com/salt"));
    assert_eq!(chat[0].5, "");

    let notes: Vec<(Option<i64>, String, bool, Option<String>)> = sqlx::query_as(
        "SELECT version,body,photo_jpeg IS NOT NULL,chat_message_id
         FROM recipe_notes WHERE recipe_id=? ORDER BY created_at",
    )
    .bind(&bob)
    .fetch_all(&db)
    .await
    .unwrap();
    assert_eq!(notes.len(), 3);
    assert_eq!(notes[0], (None, "Lovely.".to_string(), false, None));
    assert_eq!(notes[1], (Some(4), String::new(), true, None));
    assert_eq!(notes[2].0, Some(5));
    assert_eq!(notes[2].3.as_deref(), Some(chat[1].0.as_str()));

    // Ann keeps her own three rows; Bob has his own three.
    assert_eq!(count(&db, "recipe_chat_messages").await, 6);
}

#[tokio::test]
async fn pending_answers_and_proposals_do_not_travel() {
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    let state = test_state(db.clone());
    import_text(&db, "ann", &file(r#"{"title":"Soup"}"#))
        .await
        .unwrap();
    let id: String = sqlx::query_scalar("SELECT id FROM recipes WHERE user_id='ann'")
        .fetch_one(&db)
        .await
        .unwrap();
    for (n, status, state_) in [(1, "pending", ""), (2, "done", "ready")] {
        sqlx::query(
            "INSERT INTO recipe_chat_messages(id,user_id,recipe_id,role,status,change_state,proposal_json,proposal_base,created_at)
             VALUES(?,?,?,'assistant',?,?,'{\"secret\":1}','base','2026-12-01T00:00:00+00:00')",
        )
        .bind(format!("m{n}"))
        .bind("ann")
        .bind(&id)
        .bind(status)
        .bind(state_)
        .execute(&db)
        .await
        .unwrap();
    }
    let exported = body_text(
        transfer::export_recipe(State(state), user("ann"), Path(id))
            .await
            .unwrap(),
    )
    .await;
    assert!(!exported.contains("secret"));
    assert!(!exported.contains("pending"));
    assert!(exported.contains(r#""changeState":"discarded""#));
}

async fn refused_saves_nothing(recipe: &str, expected: &str) {
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    let errors = import_text(&db, "ann", &file(recipe)).await.unwrap_err();
    assert_eq!(errors, vec![expected.to_string()], "{recipe}");
    assert_eq!(count(&db, "recipes").await, 0);
    assert_eq!(count(&db, "recipe_versions").await, 0);
    assert_eq!(count(&db, "recipe_chat_messages").await, 0);
    assert_eq!(count(&db, "recipe_notes").await, 0);
}

#[tokio::test]
async fn bad_history_refuses_the_file_and_saves_nothing() {
    refused_saves_nothing(
        r#"{"title":"A","photo":"not base64!"}"#,
        "Recipe 1: the photo could not be read.",
    )
    .await;
    refused_saves_nothing(
        r#"{"title":"A","notes":[{"body":"x","photo":"***","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}]}"#,
        "Recipe 1: note 1's photo could not be read.",
    )
    .await;
    refused_saves_nothing(
        r#"{"title":"A","chat":[{"role":"assistant","content":"","status":"pending","createdAt":"2026-12-01T00:00:00Z"}]}"#,
        "Recipe 1: chat message 1 has an unknown status.",
    )
    .await;
    let (one, two) = (snapshot("A"), snapshot("B"));
    refused_saves_nothing(
        &format!(
            r#"{{"title":"A","versions":[{{"version":2,"createdAt":"2026-12-01T00:00:00Z","snapshot":{one}}},{{"version":2,"createdAt":"2026-12-01T00:00:00Z","snapshot":{two}}}]}}"#
        ),
        "Recipe 1: saved versions must be in ascending order, and version 2 is not.",
    )
    .await;
    refused_saves_nothing(
        r#"{"title":"A","versions":[{"version":1,"createdAt":"2026-12-01T00:00:00Z","snapshot":{"title":"A"}}]}"#,
        "Recipe 1: version 1 has a snapshot that could not be read.",
    )
    .await;
    refused_saves_nothing(
        r#"{"title":"A","notes":[{"body":"x","chatMessage":0,"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}]}"#,
        "Recipe 1: note 1 points at a chat message that is not there.",
    )
    .await;
    // With no versions the recipe will have version 1 (the import), no more.
    refused_saves_nothing(
        r#"{"title":"A","notes":[{"version":2,"body":"x","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}]}"#,
        "Recipe 1: note 1 is about a version the recipe will not have.",
    )
    .await;
}

#[tokio::test]
async fn a_photo_that_does_not_convert_refuses_the_file() {
    use base64::Engine as _;
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    // JPEG-shaped but undecodable: a dish photo keeps such an upload raw,
    // a note photo never does.
    let junk =
        base64::engine::general_purpose::STANDARD.encode([0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3, 4]);
    let text = file(&format!(
        r#"{{"title":"A","photo":"{junk}","notes":[{{"body":"x","photo":"{junk}","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}}]}}"#
    ));
    let errors = import_text(&db, "ann", &text).await.unwrap_err();
    assert_eq!(errors, vec!["Recipe 1: note 1's photo could not be read."]);
    assert_eq!(count(&db, "recipes").await, 0);
}

#[tokio::test]
async fn malicious_photos_refuse_the_import() {
    use base64::Engine as _;
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    let secret = super::secret_image(&super::sample_png());
    for (name, bytes) in super::malicious_images(&secret) {
        let encoded = base64::engine::general_purpose::STANDARD.encode(&bytes);
        let dish = file(&format!(r#"{{"title":"A","photo":"{encoded}"}}"#));
        assert_eq!(
            import_text(&db, "ann", &dish).await.unwrap_err(),
            vec!["Recipe 1: the photo could not be read."],
            "{name}"
        );
        let note = file(&format!(
            r#"{{"title":"A","notes":[{{"body":"x","photo":"{encoded}","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}}]}}"#
        ));
        assert_eq!(
            import_text(&db, "ann", &note).await.unwrap_err(),
            vec!["Recipe 1: note 1's photo could not be read."],
            "{name}"
        );
        assert_eq!(count(&db, "recipes").await, 0, "{name}");
    }
    let _ = std::fs::remove_file(secret);
}

#[tokio::test]
async fn images_with_trailing_bytes_or_no_end_marker_import() {
    use base64::Engine as _;
    let db = memory_db().await;
    seed_user(&db, "ann").await;
    let cases = super::edge_images();
    for (name, bytes) in &cases {
        let encoded = base64::engine::general_purpose::STANDARD.encode(bytes);
        let text = file(&format!(
            r#"{{"title":"{name}","photo":"{encoded}","notes":[{{"body":"x","photo":"{encoded}","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z"}}]}}"#
        ));
        import_text(&db, "ann", &text)
            .await
            .unwrap_or_else(|errors| panic!("{name}: {errors:?}"));
    }
    assert_eq!(count(&db, "recipes").await, cases.len() as i64);
    let dish_photos: Vec<Vec<u8>> = sqlx::query_scalar(
        "SELECT r.thumbnail_jpeg FROM recipes r JOIN recipe_notes n ON n.recipe_id=r.id",
    )
    .fetch_all(&db)
    .await
    .unwrap();
    let note_photos: Vec<Vec<u8>> = sqlx::query_scalar(
        "SELECT n.photo_jpeg FROM recipes r JOIN recipe_notes n ON n.recipe_id=r.id",
    )
    .fetch_all(&db)
    .await
    .unwrap();
    assert_eq!(dish_photos.len(), cases.len());
    assert_eq!(note_photos.len(), cases.len());
    for photo in dish_photos.into_iter().chain(note_photos) {
        assert!(photo.starts_with(&[0xFF, 0xD8, 0xFF]));
    }
}
