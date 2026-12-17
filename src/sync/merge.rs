//! Pure conflict-merge rules from sync/SCHEMA.md "Merge". Shared test vectors
//! live in `sync/fixtures/merge/*.json` (the Android suite runs the same
//! files). Nothing here does I/O or touches the database.

use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};

/// One side of a document: a tombstone, or a live JSON body.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum DocState {
    Tombstone,
    Live(Value),
}

impl DocState {
    pub(crate) fn is_deleted(&self) -> bool {
        matches!(self, Self::Tombstone)
    }

    pub(crate) fn body(&self) -> Option<&Value> {
        match self {
            Self::Tombstone => None,
            Self::Live(body) => Some(body),
        }
    }
}

/// Reads a fixture/wire document: `{deleted, body}` envelope, a bare body, or
/// `null` for absent. The `deleted` envelope flag wins; a null body under an
/// envelope is a tombstone.
#[cfg(test)]
pub(crate) fn doc_state_of(value: Option<&Value>) -> Option<DocState> {
    let value = value?;
    if value.is_null() {
        return None;
    }
    let object = value.as_object()?;
    if object
        .get("deleted")
        .and_then(Value::as_bool)
        .unwrap_or(false)
    {
        return Some(DocState::Tombstone);
    }
    match object.get("body") {
        Some(Value::Null) => Some(DocState::Tombstone),
        Some(body) => Some(DocState::Live(body.clone())),
        None => Some(DocState::Live(value.clone())),
    }
}

/// True when two document states are identical (absent equals absent).
#[cfg(test)]
pub(crate) fn same_doc(a: Option<&DocState>, b: Option<&DocState>) -> bool {
    a == b
}

fn timestamp_order(a: &str, b: &str) -> std::cmp::Ordering {
    match (
        chrono::DateTime::parse_from_rfc3339(a),
        chrono::DateTime::parse_from_rfc3339(b),
    ) {
        (Ok(first), Ok(second)) => first
            .with_timezone(&chrono::Utc)
            .cmp(&second.with_timezone(&chrono::Utc)),
        _ => a.cmp(b),
    }
}

fn newer(a: &str, b: &str) -> std::cmp::Ordering {
    timestamp_order(a, b)
}

fn string_field<'a>(body: &'a Value, name: &str) -> &'a str {
    body.get(name).and_then(Value::as_str).unwrap_or("")
}

/// Recipe body's `updatedAt`: ties go to remote, so remote wins when equal.
fn remote_updated_at_at_least(local_body: &Value, remote_body: &Value) -> bool {
    let local = string_field(local_body, "updatedAt");
    let remote = string_field(remote_body, "updatedAt");
    newer(remote, local) != std::cmp::Ordering::Less
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct RecipeMergeResult {
    pub(crate) winner: DocState,
    pub(crate) extra_version: Option<Value>,
    pub(crate) push_local: bool,
}

/// Recipe merge: if local hasn't changed since base, take remote. Otherwise
/// the newer `updatedAt` wins (ties remote), and the losing content becomes a
/// new version labelled "From another device". An edit beats a tombstone.
pub(crate) fn merge_recipe(
    local: Option<&DocState>,
    remote: &DocState,
    local_changed: bool,
    recipe_id: &str,
    next_version: i64,
    now: &str,
) -> RecipeMergeResult {
    if !local_changed || local.is_none() {
        return RecipeMergeResult {
            winner: remote.clone(),
            extra_version: None,
            push_local: false,
        };
    }
    let local = local.expect("checked above");
    if local.is_deleted() && remote.is_deleted() {
        return RecipeMergeResult {
            winner: remote.clone(),
            extra_version: None,
            push_local: false,
        };
    }
    if local.is_deleted() && !remote.is_deleted() {
        return RecipeMergeResult {
            winner: remote.clone(),
            extra_version: None,
            push_local: false,
        };
    }
    if !local.is_deleted() && remote.is_deleted() {
        return RecipeMergeResult {
            winner: local.clone(),
            extra_version: None,
            push_local: true,
        };
    }
    let local_body = local.body().expect("a live recipe has a body");
    let remote_body = remote.body().expect("a live recipe has a body");
    if local_body == remote_body {
        return RecipeMergeResult {
            winner: remote.clone(),
            extra_version: None,
            push_local: false,
        };
    }
    if remote_updated_at_at_least(local_body, remote_body) {
        let extra = version_of_losing_recipe(local_body, recipe_id, next_version, now);
        RecipeMergeResult {
            winner: remote.clone(),
            extra_version: Some(extra),
            push_local: false,
        }
    } else {
        let extra = version_of_losing_recipe(remote_body, recipe_id, next_version, now);
        RecipeMergeResult {
            winner: local.clone(),
            extra_version: Some(extra),
            push_local: true,
        }
    }
}

fn version_of_losing_recipe(body: &Value, recipe_id: &str, number: i64, now: &str) -> Value {
    let ingredients: Vec<Value> = body
        .get("ingredients")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .map(|ingredient| {
            json!({
                "name": string_field(ingredient, "name"),
                "quantity": string_field(ingredient, "quantity"),
                "unit": string_field(ingredient, "unit"),
                "optional": ingredient.get("optional").and_then(Value::as_bool).unwrap_or(false),
            })
        })
        .collect();
    let steps: Vec<Value> = body
        .get("steps")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .map(|step| {
            let ingredients: Vec<String> = step
                .get("ingredients")
                .and_then(Value::as_array)
                .into_iter()
                .flatten()
                .filter_map(Value::as_str)
                .map(String::from)
                .collect();
            json!({
                "text": string_field(step, "text"),
                "ingredients": ingredients,
            })
        })
        .collect();
    let snapshot = json!({
        "schemaVersion": 1,
        "title": string_field(body, "title"),
        "plateName": string_field(body, "plateName"),
        "description": string_field(body, "description"),
        "servings": body.get("servings").cloned().unwrap_or(Value::Null),
        "prepMinutes": body.get("prepMinutes").cloned().unwrap_or(Value::Null),
        "cookMinutes": body.get("cookMinutes").cloned().unwrap_or(Value::Null),
        "ingredients": ingredients,
        "steps": steps,
    });
    json!({
        "recipeId": recipe_id,
        "number": number,
        "label": "From another device",
        "snapshot": snapshot,
        "createdAt": now,
    })
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct DocMergeResult {
    pub(crate) winner: DocState,
    pub(crate) push_local: bool,
}

/// Note merge: newer `updatedAt` wins (ties remote); an edit beats a tombstone.
pub(crate) fn merge_note(
    local: Option<&DocState>,
    remote: &DocState,
    local_changed: bool,
) -> DocMergeResult {
    if !local_changed || local.is_none() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    let local = local.expect("checked above");
    if local.is_deleted() && remote.is_deleted() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    if local.is_deleted() && !remote.is_deleted() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    if !local.is_deleted() && remote.is_deleted() {
        return DocMergeResult {
            winner: local.clone(),
            push_local: true,
        };
    }
    let Some(local_body) = local.body() else {
        return DocMergeResult {
            winner: local.clone(),
            push_local: true,
        };
    };
    let Some(remote_body) = remote.body() else {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    };
    if local_body == remote_body {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    let local_at = string_field(local_body, "updatedAt");
    let remote_at = string_field(remote_body, "updatedAt");
    if newer(remote_at, local_at) != std::cmp::Ordering::Less {
        DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        }
    } else {
        DocMergeResult {
            winner: local.clone(),
            push_local: true,
        }
    }
}

fn change_state_rank(state: &str) -> i32 {
    match state {
        "" => 0,
        "failed" => 1,
        "ready" => 2,
        "applied" | "discarded" => 3,
        _ => 0,
    }
}

/// Chat merge: take remote except the higher `changeState`
/// (`"" < failed < ready < applied = discarded`, remote wins an
/// applied/discarded tie).
pub(crate) fn merge_chat(
    local: Option<&DocState>,
    remote: &DocState,
    local_changed: bool,
) -> DocMergeResult {
    if !local_changed || local.is_none() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    let local = local.expect("checked above");
    if remote.is_deleted() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    if local.is_deleted() {
        return DocMergeResult {
            winner: local.clone(),
            push_local: true,
        };
    }
    let Some(local_body) = local.body() else {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    };
    let Some(remote_body) = remote.body() else {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    };
    let local_state = string_field(local_body, "changeState");
    let remote_state = string_field(remote_body, "changeState");
    if change_state_rank(local_state) > change_state_rank(remote_state) {
        let mut winner = remote_body.clone();
        if let Value::Object(map) = &mut winner {
            map.insert("changeState".into(), Value::String(local_state.to_string()));
        }
        return DocMergeResult {
            winner: DocState::Live(winner),
            push_local: true,
        };
    }
    DocMergeResult {
        winner: remote.clone(),
        push_local: false,
    }
}

/// Version conflict by document id: deletions win; otherwise the hub copy
/// stays put.
pub(crate) fn merge_version(
    local: Option<&DocState>,
    remote: &DocState,
    local_changed: bool,
) -> DocMergeResult {
    if !local_changed || local.is_none() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    let local = local.expect("checked above");
    if remote.is_deleted() {
        return DocMergeResult {
            winner: remote.clone(),
            push_local: false,
        };
    }
    if local.is_deleted() {
        return DocMergeResult {
            winner: local.clone(),
            push_local: true,
        };
    }
    DocMergeResult {
        winner: remote.clone(),
        push_local: false,
    }
}

/// One local version as the clash planner reads it.
#[derive(Debug, Clone)]
pub(crate) struct VersionRef {
    pub(crate) id: String,
    pub(crate) number: i64,
    pub(crate) created_at: String,
    pub(crate) body: Value,
}

/// A local note's version pointer (None for a whole-recipe note).
#[derive(Debug, Clone)]
pub(crate) struct NoteVersionRef {
    pub(crate) id: String,
    pub(crate) version: Option<i64>,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct VersionRenumber {
    pub(crate) id: String,
    pub(crate) old_number: i64,
    pub(crate) new_number: i64,
    /// The version body with its number updated.
    pub(crate) body: Value,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct NoteVersionUpdate {
    pub(crate) id: String,
    pub(crate) version: i64,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub(crate) struct VersionClashPlan {
    pub(crate) renumbered: Vec<VersionRenumber>,
    pub(crate) note_updates: Vec<NoteVersionUpdate>,
}

/// Version number clash: local-only versions whose number collides with an
/// incoming hub version get numbers above `max_number`, in `createdAt` order.
/// Local notes pointing at the old numbers move with their version.
pub(crate) fn plan_version_clash(
    local_versions: &[VersionRef],
    incoming_numbers: &HashSet<i64>,
    max_number: i64,
    notes: &[NoteVersionRef],
) -> VersionClashPlan {
    let mut colliding: Vec<&VersionRef> = local_versions
        .iter()
        .filter(|version| incoming_numbers.contains(&version.number))
        .collect();
    colliding.sort_by(|a, b| {
        (a.created_at.as_str(), a.id.as_str()).cmp(&(b.created_at.as_str(), b.id.as_str()))
    });
    if colliding.is_empty() {
        return VersionClashPlan::default();
    }
    let mut next = max_number;
    let mut renumbered = Vec::with_capacity(colliding.len());
    let mut moved: HashMap<i64, i64> = HashMap::new();
    for version in colliding {
        next += 1;
        let mut patched = version.body.clone();
        if let Value::Object(map) = &mut patched {
            map.insert("number".into(), json!(next));
        }
        moved.insert(version.number, next);
        renumbered.push(VersionRenumber {
            id: version.id.clone(),
            old_number: version.number,
            new_number: next,
            body: patched,
        });
    }
    let note_updates = notes
        .iter()
        .filter_map(|note| {
            let old = note.version?;
            moved.get(&old).map(|&version| NoteVersionUpdate {
                id: note.id.clone(),
                version,
            })
        })
        .collect();
    VersionClashPlan {
        renumbered,
        note_updates,
    }
}
