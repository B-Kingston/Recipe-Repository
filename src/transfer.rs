//! JSON export and import of the recipe library.
//!
//! One interchange format serves this web app and the Android app
//! (`android/app/src/main/java/com/reciperepository/app/domain/RecipeTransfer.kt`;
//! keep the two in step):
//!
//! ```json
//! {"format":"recipe-repository","version":1,"exportedAt":"2026-12-08T10:00:00+00:00",
//!  "recipes":[{"title":"Shakshuka","plateName":"Shakshuka","description":"Eggs poached in tomato sauce.",
//!              "servings":4,"servingChoices":[1,2,4,6,8],"prepMinutes":10,"cookMinutes":25,
//!              "folder":"breakfast","cuisine":"other",
//!              "ingredients":[{"name":"eggs","quantity":"6","unit":"","optional":false}],
//!              "steps":[{"text":"Poach the eggs.","ingredients":["6 eggs"]}],
//!              "sources":[{"title":"Reel","url":"https://example.com/reel"}],
//!              "photo":"<base64 of a JPEG>",
//!              "versions":[{"version":1,"label":"Recipe created with AI","createdAt":"2026-12-01T09:00:00+00:00",
//!                           "snapshot":{"schemaVersion":1,"title":"Shakshuka", ...}}],
//!              "chat":[{"role":"user","content":"Can I use feta?","status":"done","changeLabel":"",
//!                       "changeState":"","sources":[],"createdAt":"2026-12-02T18:00:00+00:00"}],
//!              "notes":[{"version":1,"body":"Used less chilli.","photo":"<base64 of a JPEG>","chatMessage":0,
//!                        "createdAt":"2026-12-03T19:00:00+00:00","updatedAt":"2026-12-03T19:00:00+00:00"}]}]}
//! ```
//!
//! `photo`, `versions`, `chat`, and `notes` are optional (missing means none).
//! `versions` ascend by number and each `snapshot` is a stored recipe
//! snapshot. `chat` is in conversation order (roles `user`, `assistant`,
//! `change`; statuses `done`, `failed`, `needs_settings`; change states
//! empty, `applied`, `discarded`, `failed`). A note's `version` is null for
//! the whole recipe, and its `chatMessage` is a 0-based index into that
//! recipe's `chat` or null. Photos are standard base64 (with padding) of a JPEG.
//!
//! Import reads only that envelope. Any other JSON is refused. Source links
//! must be web links. Each recipe travels with its dish photo, notes (and
//! their photos), chat history, and version history; accounts and settings
//! never do (no usernames, passwords, emails, AI logins, groups, sharing),
//! nor do derived data (the cooking chart, embeddings, video step moments,
//! photo candidates, drafts, pending chat proposals). Every imported recipe
//! is a new one; nothing is replaced, and an "Imported from JSON" version is
//! recorded on top of the imported history.
//! The whole file is checked before anything is saved, so a bad entry saves
//! nothing.

use std::{collections::HashSet, sync::Arc};

use axum::{
    Json,
    extract::{Multipart, Path, State, multipart::MultipartError},
    http::header,
    response::{Html, IntoResponse, Response},
};
use base64::{Engine as _, engine::general_purpose::STANDARD as BASE64};
use chrono::Utc;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sqlx::SqlitePool;

use crate::{
    AppState, AuthUser, RecipeSnapshot, Result, SnapshotIngredient, SnapshotStep, Source, folders,
    htmx::{Flash, flash_redirect},
    recipes::{self, ChatData, NoteData, RecipeData, VersionData},
    render, stamp,
};

const FORMAT: &str = "recipe-repository";
const VERSION: u64 = 1;
/// Largest upload the import route accepts.
pub(crate) const IMPORT_LIMIT: usize = 64 * 1024 * 1024;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TransferFile {
    format: &'static str,
    version: u64,
    exported_at: String,
    recipes: Vec<TransferRecipe>,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct TransferRecipe {
    pub(crate) title: String,
    pub(crate) plate_name: String,
    pub(crate) description: String,
    pub(crate) servings: Option<i64>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) serving_choices: Vec<i64>,
    pub(crate) prep_minutes: Option<i64>,
    pub(crate) cook_minutes: Option<i64>,
    pub(crate) folder: String,
    pub(crate) cuisine: String,
    pub(crate) ingredients: Vec<TransferIngredient>,
    pub(crate) steps: Vec<TransferStep>,
    pub(crate) sources: Vec<TransferSource>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) photo: Option<String>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) versions: Vec<TransferVersion>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) chat: Vec<TransferChat>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) notes: Vec<TransferNote>,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct TransferVersion {
    pub(crate) version: i64,
    pub(crate) label: String,
    pub(crate) created_at: String,
    pub(crate) snapshot: Value,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct TransferChat {
    pub(crate) role: String,
    pub(crate) content: String,
    pub(crate) status: String,
    pub(crate) change_label: String,
    pub(crate) change_state: String,
    pub(crate) sources: Vec<TransferSource>,
    pub(crate) created_at: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct TransferNote {
    pub(crate) version: Option<i64>,
    pub(crate) body: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) photo: Option<String>,
    pub(crate) chat_message: Option<i64>,
    pub(crate) created_at: String,
    pub(crate) updated_at: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct TransferIngredient {
    pub(crate) name: String,
    pub(crate) quantity: String,
    pub(crate) unit: String,
    pub(crate) optional: bool,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
pub(crate) struct TransferStep {
    pub(crate) text: String,
    pub(crate) ingredients: Vec<String>,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
pub(crate) struct TransferSource {
    pub(crate) title: String,
    pub(crate) url: String,
}

impl From<RecipeData> for TransferRecipe {
    fn from(data: RecipeData) -> Self {
        Self {
            title: data.title,
            plate_name: data.plate_name,
            description: data.description,
            servings: data.servings,
            serving_choices: data.serving_choices,
            prep_minutes: data.prep_minutes,
            cook_minutes: data.cook_minutes,
            folder: data.folder,
            cuisine: data.cuisine,
            ingredients: data
                .ingredients
                .into_iter()
                .map(|ingredient| TransferIngredient {
                    name: ingredient.name,
                    quantity: ingredient.quantity,
                    unit: ingredient.unit,
                    optional: ingredient.optional,
                })
                .collect(),
            steps: data
                .steps
                .into_iter()
                .map(|step| TransferStep {
                    text: step.text,
                    ingredients: step.ingredients,
                })
                .collect(),
            sources: data
                .sources
                .into_iter()
                .map(|source| TransferSource {
                    title: source.title,
                    url: source.url,
                })
                .collect(),
            photo: data.photo.map(|jpeg| BASE64.encode(jpeg)),
            versions: data
                .versions
                .into_iter()
                .map(|version| TransferVersion {
                    version: version.version,
                    label: version.label,
                    created_at: version.created_at,
                    snapshot: serde_json::to_value(version.snapshot).unwrap_or_default(),
                })
                .collect(),
            chat: data
                .chat
                .into_iter()
                .map(|message| TransferChat {
                    role: message.role,
                    content: message.content,
                    status: message.status,
                    change_label: message.change_label,
                    change_state: message.change_state,
                    sources: message
                        .sources
                        .into_iter()
                        .map(|source| TransferSource {
                            title: source.title,
                            url: source.url,
                        })
                        .collect(),
                    created_at: message.created_at,
                })
                .collect(),
            notes: data
                .notes
                .into_iter()
                .map(|note| TransferNote {
                    version: note.version,
                    body: note.body,
                    photo: note.photo.map(|jpeg| BASE64.encode(jpeg)),
                    chat_message: note.chat_message.map(|index| index as i64),
                    created_at: note.created_at,
                    updated_at: note.updated_at,
                })
                .collect(),
        }
    }
}

/// `GET /settings/library-data`: the export links and the import form.
pub(crate) async fn page(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    flash: Flash,
) -> Result<Html<String>> {
    let notice = if flash.is("library_imported") {
        "Recipes imported. They are in your library now."
    } else {
        ""
    };
    render_page(&state.db, &user.id, notice, Vec::new()).await
}

/// `GET /settings/library-data/export`: every recipe in the library, one file.
pub(crate) async fn export_all(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
) -> Result<Response> {
    let mut entries = Vec::new();
    for id in recipes::library_ids(&state.db, &user.id).await? {
        let data = recipes::recipe_data(&state.db, &user.id, &id).await?;
        entries.push(TransferRecipe::from(data));
    }
    let filename = format!("recipes-{}.json", Utc::now().format("%Y-%m-%d"));
    Ok(json_download(&filename, entries))
}

/// `GET /recipes/{id}/export`: one recipe, as a file named after its title.
pub(crate) async fn export_recipe(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    Path(id): Path<String>,
) -> Result<Response> {
    let data = recipes::recipe_data(&state.db, &user.id, &id).await?;
    let filename = format!("{}.json", file_stem(&data.title));
    Ok(json_download(&filename, vec![TransferRecipe::from(data)]))
}

/// `POST /settings/library-data/import`: adds the recipes of an uploaded file.
/// A file that fails any check saves nothing; the page then lists the problems.
pub(crate) async fn import(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
    mut form: Multipart,
) -> Result<Response> {
    let upload = match file_bytes(&mut form).await {
        Ok(upload) => upload,
        Err(_) => return refused(&state.db, &user.id, vec![unreadable()]).await,
    };
    let text = match String::from_utf8(upload) {
        Ok(text) => text,
        Err(_) => {
            return refused(
                &state.db,
                &user.id,
                vec!["The file is not UTF-8 text.".into()],
            )
            .await;
        }
    };
    if text.trim().is_empty() {
        let message = "Choose a JSON file to import.".to_string();
        return refused(&state.db, &user.id, vec![message]).await;
    }
    let mut entries = match read(&text) {
        Ok(entries) => entries,
        Err(errors) => return refused(&state.db, &user.id, errors).await,
    };
    // After every JSON check, before the write: ffmpeg runs here.
    if let Err(errors) = normalize_photos(&mut entries).await {
        return refused(&state.db, &user.id, errors).await;
    }
    save(&state.db, &user.id, &entries).await?;
    Ok(flash_redirect(
        "/settings/library-data#library-data-import",
        "library_imported",
    ))
}

/// Reads an import file. Every recipe must pass, or the file is refused
/// with one line per problem.
pub(crate) fn read(input: &str) -> std::result::Result<Vec<RecipeData>, Vec<String>> {
    let entries = envelope(input).map_err(|error| vec![error])?;
    if entries.is_empty() {
        return Err(vec!["The file has no recipes.".into()]);
    }
    let mut recipes = Vec::with_capacity(entries.len());
    let mut errors = Vec::new();
    for (index, entry) in entries.into_iter().enumerate() {
        let number = index + 1;
        let checked_entry = serde_json::from_value::<TransferRecipe>(entry)
            .map_err(|error| format!("Recipe {number}: {error}"))
            .and_then(|recipe| checked(number, recipe));
        match checked_entry {
            Ok(recipe) => recipes.push(recipe),
            Err(error) => errors.push(error),
        }
    }
    if errors.is_empty() {
        Ok(recipes)
    } else {
        Err(errors)
    }
}

/// Runs every photo of the file through the same conversion an uploaded
/// photo gets (the dish photo like a dish-photo upload, note photos like a
/// note-photo upload). `read` left them as decoded bytes. A photo that does
/// not convert refuses the file.
pub(crate) async fn normalize_photos(
    entries: &mut [RecipeData],
) -> std::result::Result<(), Vec<String>> {
    let mut errors = Vec::new();
    for (index, entry) in entries.iter_mut().enumerate() {
        let number = index + 1;
        if let Some(raw) = entry.photo.take() {
            match recipes::normalize_upload_jpeg(&raw, recipes::DISH_PHOTO_FILTER, true).await {
                Ok(jpeg) => entry.photo = Some(jpeg),
                Err(_) => errors.push(format!("Recipe {number}: the photo could not be read.")),
            }
        }
        for (position, note) in entry.notes.iter_mut().enumerate() {
            if let Some(raw) = note.photo.take() {
                match recipes::normalize_upload_jpeg(&raw, recipes::NOTE_PHOTO_FILTER, false).await
                {
                    Ok(jpeg) => note.photo = Some(jpeg),
                    Err(_) => errors.push(format!(
                        "Recipe {number}: note {}'s photo could not be read.",
                        position + 1
                    )),
                }
            }
        }
    }
    if errors.is_empty() {
        Ok(())
    } else {
        Err(errors)
    }
}

/// Saves each recipe as a new one in one transaction: its content, dish
/// photo, and imported versions, then an "Imported from JSON" version on top
/// of them (so the newest version matches the recipe), then its chat and notes.
pub(crate) async fn save(db: &SqlitePool, user_id: &str, entries: &[RecipeData]) -> Result<()> {
    let mut tx = recipes::begin_write(db).await?;
    for entry in entries {
        let id = recipes::insert_recipe(&mut tx, user_id, entry).await?;
        recipes::record_version(&mut tx, user_id, &id, "Imported from JSON").await?;
        recipes::insert_conversation(&mut tx, user_id, &id, entry).await?;
    }
    tx.commit().await?;
    Ok(())
}

/// The uploaded file's bytes, or none when no file was sent.
async fn file_bytes(form: &mut Multipart) -> std::result::Result<Vec<u8>, MultipartError> {
    let mut upload = Vec::new();
    while let Some(field) = form.next_field().await? {
        if field.name() == Some("file") {
            upload = field.bytes().await?.to_vec();
        }
    }
    Ok(upload)
}

fn unreadable() -> String {
    format!(
        "The import could not be read. Files are limited to {} MiB.",
        IMPORT_LIMIT >> 20
    )
}

/// Shows the import page again with the problems. Nothing was saved.
async fn refused(db: &SqlitePool, user_id: &str, errors: Vec<String>) -> Result<Response> {
    Ok(render_page(db, user_id, "", errors).await?.into_response())
}

async fn render_page(
    db: &SqlitePool,
    user_id: &str,
    notice: &'static str,
    errors: Vec<String>,
) -> Result<Html<String>> {
    let total = recipes::library_ids(db, user_id).await?.len();
    render(crate::LibraryDataTemplate {
        total,
        notice,
        errors,
    })
}

/// The recipe entries of the envelope, after its checks in this order: the
/// format must name this app, the version must be 1, and `recipes` must be a list.
fn envelope(input: &str) -> std::result::Result<Vec<Value>, String> {
    const NOT_THIS_APP: &str = "This is not a Recipe Repository JSON file.";
    let value: Value = serde_json::from_str(input)
        .map_err(|error| format!("The JSON could not be read: {error}"))?;
    let Value::Object(mut object) = value else {
        return Err(NOT_THIS_APP.into());
    };
    if object.get("format").and_then(Value::as_str) != Some(FORMAT) {
        return Err(NOT_THIS_APP.into());
    }
    if object.get("version").and_then(Value::as_u64) != Some(VERSION) {
        let version = object
            .get("version")
            .map_or("none".to_string(), Value::to_string);
        return Err(format!(
            "This file is version {version}; this app reads version {VERSION}."
        ));
    }
    match object.remove("recipes") {
        Some(Value::Array(recipes)) => Ok(recipes),
        _ => Err("The file has no \"recipes\" list.".into()),
    }
}

/// Checks one entry and turns it into a `RecipeData`. An unknown folder or
/// cuisine slug is dropped, as the library drops unknown pins.
pub(crate) fn checked(
    number: usize,
    recipe: TransferRecipe,
) -> std::result::Result<RecipeData, String> {
    let title = recipe.title.trim();
    if title.is_empty() {
        return Err(format!("Recipe {number}: the title is required."));
    }
    let servings = non_negative(number, "servings", recipe.servings)?;
    let serving_choices = crate::scale::serving_choices(servings, &recipe.serving_choices);
    let prep_minutes = non_negative(number, "prep time", recipe.prep_minutes)?;
    let cook_minutes = non_negative(number, "cook time", recipe.cook_minutes)?;
    let ingredients = recipe
        .ingredients
        .into_iter()
        .enumerate()
        .map(|(index, ingredient)| {
            let name = ingredient.name.trim();
            if name.is_empty() {
                return Err(format!(
                    "Recipe {number}: ingredient {} has no name.",
                    index + 1
                ));
            }
            Ok(SnapshotIngredient {
                name: name.into(),
                quantity: ingredient.quantity.trim().into(),
                unit: ingredient.unit.trim().into(),
                optional: ingredient.optional,
            })
        })
        .collect::<std::result::Result<Vec<_>, String>>()?;
    let steps = recipe
        .steps
        .into_iter()
        .enumerate()
        .map(|(index, step)| {
            let text = step.text.trim();
            if text.is_empty() {
                return Err(format!("Recipe {number}: step {} has no text.", index + 1));
            }
            Ok(SnapshotStep {
                text: text.into(),
                ingredients: step
                    .ingredients
                    .iter()
                    .map(|line| line.trim())
                    .filter(|line| !line.is_empty())
                    .map(String::from)
                    .collect(),
            })
        })
        .collect::<std::result::Result<Vec<_>, String>>()?;
    let mut seen = HashSet::new();
    let mut sources = Vec::new();
    for (index, source) in recipe.sources.into_iter().enumerate() {
        let url = source.url.trim();
        if !is_web_link(url) {
            return Err(format!(
                "Recipe {number}: source {} is not a web link.",
                index + 1
            ));
        }
        if seen.insert(url.to_string()) {
            sources.push(Source {
                title: source.title.trim().into(),
                url: url.into(),
            });
        }
    }
    let photo = match recipe.photo {
        Some(text) => Some(
            decode_photo(&text)
                .ok_or_else(|| format!("Recipe {number}: the photo could not be read."))?,
        ),
        None => None,
    };
    let versions = checked_versions(number, recipe.versions)?;
    let chat = checked_chat(number, recipe.chat)?;
    // The "Imported from JSON" version goes on top of the imported ones.
    let newest_version = versions.last().map_or(0, |last| last.version) + 1;
    let notes = checked_notes(number, recipe.notes, newest_version, chat.len())?;
    let folder = folders::Shelf::Dishes
        .pinnable(recipe.folder.trim())
        .map_or("", |folder| folder.slug);
    let cuisine = folders::Shelf::Cuisines
        .pinnable(recipe.cuisine.trim())
        .map_or("", |cuisine| cuisine.slug);
    Ok(RecipeData {
        title: title.into(),
        plate_name: recipes::clean_plate_name(recipe.plate_name.trim()),
        description: recipe.description.trim().into(),
        servings,
        serving_choices,
        prep_minutes,
        cook_minutes,
        folder: folder.into(),
        cuisine: cuisine.into(),
        ingredients,
        steps,
        sources,
        photo,
        versions,
        chat,
        notes,
    })
}

/// Standard base64 (padding required, line breaks tolerated) to the bytes of
/// a photo; none when it is not base64 or holds nothing.
fn decode_photo(text: &str) -> Option<Vec<u8>> {
    let compact: String = text.chars().filter(|c| !c.is_whitespace()).collect();
    BASE64
        .decode(compact)
        .ok()
        .filter(|bytes| !bytes.is_empty())
}

/// An RFC3339 timestamp, rewritten in UTC as the library stores them.
pub(crate) fn timestamp(text: &str) -> Option<String> {
    chrono::DateTime::parse_from_rfc3339(text.trim())
        .ok()
        .map(|time| time.with_timezone(&Utc).to_rfc3339())
}

pub(crate) fn checked_versions(
    number: usize,
    versions: Vec<TransferVersion>,
) -> std::result::Result<Vec<VersionData>, String> {
    let mut checked: Vec<VersionData> = Vec::with_capacity(versions.len());
    for (index, version) in versions.into_iter().enumerate() {
        let place = index + 1;
        if version.version < 1 {
            return Err(format!(
                "Recipe {number}: saved version {place} must be numbered 1 or more."
            ));
        }
        if version.version > 1_000_000_000 {
            return Err(format!(
                "Recipe {number}: saved version {place} must be numbered at most 1,000,000,000."
            ));
        }
        if checked
            .last()
            .is_some_and(|last| version.version <= last.version)
        {
            return Err(format!(
                "Recipe {number}: saved versions must be in ascending order, and version {} is not.",
                version.version
            ));
        }
        let snapshot = serde_json::from_value::<RecipeSnapshot>(version.snapshot)
            .ok()
            .filter(|snapshot| snapshot.schema_version == recipes::SNAPSHOT_SCHEMA_VERSION)
            .ok_or_else(|| {
                format!(
                    "Recipe {number}: version {} has a snapshot that could not be read.",
                    version.version
                )
            })?;
        let created_at = timestamp(&version.created_at).ok_or_else(|| {
            format!(
                "Recipe {number}: version {} has no valid date.",
                version.version
            )
        })?;
        checked.push(VersionData {
            version: version.version,
            label: version.label.trim().into(),
            created_at,
            snapshot,
        });
    }
    Ok(checked)
}

pub(crate) fn checked_chat(
    number: usize,
    chat: Vec<TransferChat>,
) -> std::result::Result<Vec<ChatData>, String> {
    let mut checked = Vec::with_capacity(chat.len());
    for (index, message) in chat.into_iter().enumerate() {
        checked.push(checked_chat_message(
            number,
            index + 1,
            &message.role,
            message.content,
            &message.status,
            &message.change_label,
            &message.change_state,
            message.sources,
            &message.created_at,
            false,
        )?);
    }
    Ok(checked)
}

/// Checks one chat message's fields and sources. `allow_ready` lets a sync
/// document carry a proposal still awaiting Accept; recipe import turns such
/// rows into discarded, so its validator refuses them.
#[allow(clippy::too_many_arguments)]
pub(crate) fn checked_chat_message(
    number: usize,
    place: usize,
    role: &str,
    content: String,
    status: &str,
    change_label: &str,
    change_state: &str,
    source_list: Vec<TransferSource>,
    created_at: &str,
    allow_ready: bool,
) -> std::result::Result<ChatData, String> {
    if !["user", "assistant", "change"].contains(&role) {
        return Err(format!(
            "Recipe {number}: chat message {place} has an unknown role."
        ));
    }
    if !["done", "failed", "needs_settings"].contains(&status) {
        return Err(format!(
            "Recipe {number}: chat message {place} has an unknown status."
        ));
    }
    let allowed_states: &[&str] = if allow_ready {
        &["", "ready", "applied", "discarded", "failed"]
    } else {
        &["", "applied", "discarded", "failed"]
    };
    if !allowed_states.contains(&change_state) {
        return Err(format!(
            "Recipe {number}: chat message {place} has an unknown change state."
        ));
    }
    let mut sources = Vec::new();
    for source in source_list {
        let url = source.url.trim();
        if !is_web_link(url) {
            return Err(format!(
                "Recipe {number}: chat message {place} has a source that is not a web link."
            ));
        }
        sources.push(Source {
            title: source.title.trim().into(),
            url: url.into(),
        });
    }
    let created_at = timestamp(created_at)
        .ok_or_else(|| format!("Recipe {number}: chat message {place} has no valid date."))?;
    Ok(ChatData {
        role: role.into(),
        content,
        status: status.into(),
        change_label: change_label.trim().into(),
        change_state: change_state.into(),
        sources,
        created_at,
    })
}

pub(crate) fn checked_notes(
    number: usize,
    notes: Vec<TransferNote>,
    newest_version: i64,
    chat_len: usize,
) -> std::result::Result<Vec<NoteData>, String> {
    let mut checked = Vec::with_capacity(notes.len());
    for (index, note) in notes.into_iter().enumerate() {
        let place = index + 1;
        let photo = match note.photo {
            Some(text) => Some(decode_photo(&text).ok_or_else(|| {
                format!("Recipe {number}: note {place}'s photo could not be read.")
            })?),
            None => None,
        };
        let body = checked_note_body(number, place, &note.body, photo.is_some())?;
        if note
            .version
            .is_some_and(|version| version < 1 || version > newest_version)
        {
            return Err(format!(
                "Recipe {number}: note {place} is about a version the recipe will not have."
            ));
        }
        let chat_message = match note.chat_message {
            None => None,
            Some(at) if at >= 0 && (at as usize) < chat_len => Some(at as usize),
            Some(_) => {
                return Err(format!(
                    "Recipe {number}: note {place} points at a chat message that is not there."
                ));
            }
        };
        let (created_at, updated_at) =
            checked_note_dates(number, place, &note.created_at, &note.updated_at)?;
        checked.push(NoteData {
            version: note.version,
            body,
            photo,
            chat_message,
            created_at,
            updated_at,
        });
    }
    Ok(checked)
}

/// The text of one note, trimmed with Windows line endings folded to `\n`;
/// it must have text or a photo, as the table's CHECK requires.
pub(crate) fn checked_note_body(
    number: usize,
    place: usize,
    body: &str,
    has_photo: bool,
) -> std::result::Result<String, String> {
    let body = body.trim().replace("\r\n", "\n");
    if body.is_empty() && !has_photo {
        return Err(format!(
            "Recipe {number}: note {place} has no text and no photo."
        ));
    }
    Ok(body)
}

/// A note's two RFC3339 timestamps, rewritten in UTC like the library stores
/// them.
pub(crate) fn checked_note_dates(
    number: usize,
    place: usize,
    created_at: &str,
    updated_at: &str,
) -> std::result::Result<(String, String), String> {
    let created_at = timestamp(created_at)
        .ok_or_else(|| format!("Recipe {number}: note {place} has no valid date."))?;
    let updated_at = timestamp(updated_at)
        .ok_or_else(|| format!("Recipe {number}: note {place} has no valid date."))?;
    Ok((created_at, updated_at))
}

fn non_negative(
    number: usize,
    label: &str,
    value: Option<i64>,
) -> std::result::Result<Option<i64>, String> {
    match value {
        Some(minutes) if minutes < 0 => {
            Err(format!("Recipe {number}: {label} cannot be negative."))
        }
        value => Ok(value),
    }
}

/// Sources open in a browser, so only `http` and `https` links are kept.
fn is_web_link(url: &str) -> bool {
    url.starts_with("http://") || url.starts_with("https://")
}

/// A file name stem from a title: lowercase ASCII words joined by hyphens.
fn file_stem(title: &str) -> String {
    let words: Vec<String> = title
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|word| !word.is_empty())
        .map(str::to_ascii_lowercase)
        .collect();
    if words.is_empty() {
        "recipe".to_string()
    } else {
        words.join("-")
    }
}

fn json_download(filename: &str, entries: Vec<TransferRecipe>) -> Response {
    let file = TransferFile {
        format: FORMAT,
        version: VERSION,
        exported_at: stamp(),
        recipes: entries,
    };
    (
        [(
            header::CONTENT_DISPOSITION,
            format!("attachment; filename=\"{filename}\""),
        )],
        Json(file),
    )
        .into_response()
}
