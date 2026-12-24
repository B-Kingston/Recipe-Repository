use super::*;
use crate::model_updates::{Catalog, dismiss, newer_model, pending};
use axum::extract::State;

fn catalog() -> Catalog {
    let model = |family: &str, date: &str| serde_json::json!({"family": family, "release_date": date, "tool_call": true});
    serde_json::from_value(serde_json::json!({"anthropic": {"models": {
        "claude-opus-5-5": model("claude-opus", "2026-09-22"),
        "claude-opus-5-6": model("claude-opus", "2026-12-21"),
        "claude-opus-5-7-fast": model("claude-opus", "2026-12-22"),
        "claude-sonnet-5-6": model("claude-sonnet", "2026-12-21"),
    }}}))
    .unwrap()
}

#[test]
fn a_newer_model_is_the_same_line_only() {
    let catalog = catalog();
    let newer = |current| newer_model(&catalog, "anthropic", current);
    assert_eq!(newer("claude-opus-5-5").as_deref(), Some("claude-opus-5-6"));
    assert_eq!(newer("claude-opus-5-6"), None);
    assert_eq!(newer("an-unknown-model"), None);
}

#[tokio::test]
async fn the_notice_follows_the_chosen_model_and_can_be_dismissed() {
    let db = memory_db().await;
    sqlx::query(
        "INSERT INTO users (id, username, password_hash, created_at) VALUES ('u1','alice','x','2026-01-01T00:00:00+00:00')",
    )
    .execute(&db)
    .await
    .unwrap();
    let state = test_state(db.clone());
    let set = |key: &'static str, value: &'static str| {
        let db = db.clone();
        async move { crate::set_app_setting(&db, "u1", key, value).await.unwrap() }
    };
    set("ai_provider", "claude").await;
    set("claude_model", "claude-opus-5-5").await;
    set(
        "model_update",
        r#"{"current":"claude-opus-5-5","newer":"claude-opus-5-6","rebuild":false}"#,
    )
    .await;
    assert!(pending(&state, "u1").await.unwrap().is_some());
    set("claude_model", "claude-opus-5-6").await;
    assert!(pending(&state, "u1").await.unwrap().is_none());
    set("claude_model", "claude-opus-5-5").await;
    let _ = dismiss(State(state.clone()), user("u1")).await.unwrap();
    assert!(pending(&state, "u1").await.unwrap().is_none());
}
