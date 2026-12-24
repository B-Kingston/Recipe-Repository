use crate::auth::add_user;
use crate::{
    AI_ONBOARDING_COMPLETED, AI_ONBOARDING_SKIPPED, AppState, CODEX_PI_PROVIDER,
    ClaudeAuthoriseTemplate, ClaudeFlow, CodexAuthoriseTemplate, CodexFlow, PROVIDER_CLAUDE,
    ai_onboarding_state, ai_provider, app_setting, find_endpoint, finish_subscription_sign_in,
    list_endpoints, routes, set_ai_onboarding_state, store_pi_credential,
};
use askama::Template;
use axum::{
    Router,
    body::Body,
    http::{HeaderMap, Request, StatusCode, header},
    response::Response,
};
use chrono::Utc;
use serde_json::json;
use sqlx::SqlitePool;
use std::sync::Arc;
use std::time::Instant;
use tower::ServiceExt;

use super::{body_text as body, memory_db as database, test_state as state};

fn location(response: &Response) -> &str {
    response.headers()[header::LOCATION].to_str().unwrap()
}

fn header(response: &Response, name: &str) -> Option<String> {
    response
        .headers()
        .get(name)
        .map(|value| value.to_str().unwrap().to_string())
}

fn cookies(response: &Response) -> Vec<String> {
    response
        .headers()
        .get_all(header::SET_COOKIE)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .map(|value| value.split(';').next().unwrap().to_string())
        .collect()
}

fn session_cookie(response: &Response) -> String {
    cookies(response)
        .into_iter()
        .find(|cookie| cookie.starts_with("recipe_session="))
        .expect("the response sets a session cookie")
}

fn flash_cookie(response: &Response) -> Option<String> {
    cookies(response)
        .into_iter()
        .find(|cookie| cookie.starts_with("recipe_flash="))
}

fn get(path: &str, cookie: Option<&str>) -> Request<Body> {
    let mut builder = Request::builder().uri(path);
    if let Some(cookie) = cookie {
        builder = builder.header(header::COOKIE, cookie);
    }
    builder.body(Body::empty()).unwrap()
}

fn post_with(
    path: &str,
    cookie: Option<&str>,
    form: &str,
    extra: &[(&str, &str)],
) -> Request<Body> {
    let mut builder = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded");
    if let Some(cookie) = cookie {
        builder = builder.header(header::COOKIE, cookie);
    }
    for (name, value) in extra {
        builder = builder.header(*name, *value);
    }
    builder.body(Body::from(form.to_string())).unwrap()
}

fn post(path: &str, cookie: Option<&str>, form: &str) -> Request<Body> {
    post_with(path, cookie, form, &[])
}

async fn user_id(db: &SqlitePool, username: &str) -> String {
    sqlx::query_scalar("SELECT id FROM users WHERE username = ?")
        .bind(username)
        .fetch_one(db)
        .await
        .unwrap()
}

/// A fresh install whose first account was created through `POST /setup`;
/// the setup response redirects to the guided AI setup and signs git in.
async fn fresh_account() -> (Arc<AppState>, Router, String, String) {
    let db = database().await;
    let state = state(db);
    let app = routes(state.clone());
    let response = app
        .clone()
        .oneshot(post(
            "/setup",
            None,
            "username=alice&password=secret-pass&confirm_password=secret-pass",
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&response), "/onboarding");
    let cookie = session_cookie(&response);
    let id = user_id(&state.db, "alice").await;
    (state, app, cookie, id)
}

/// A second account (bob) signed in on another browser.
async fn bob_account(state: &Arc<AppState>, app: &Router) -> (String, String) {
    let bob_id = add_user(&state.db, "bob", "bob-secret", "bob-secret")
        .await
        .unwrap();
    let response = app
        .clone()
        .oneshot(post("/login", None, "username=bob&password=bob-secret"))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&response), "/onboarding");
    (bob_id, session_cookie(&response))
}

#[tokio::test]
async fn setup_lands_in_the_guided_ai_setup_and_fresh_visits_do_too() {
    let db = database().await;
    let state = state(db.clone());
    let app = routes(state.clone());
    let setup = app
        .clone()
        .oneshot(post(
            "/setup",
            None,
            "username=alice&password=secret-pass&confirm_password=secret-pass",
        ))
        .await
        .unwrap();
    assert_eq!(setup.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&setup), "/onboarding");
    let cookie = session_cookie(&setup);

    // The guide shows the three provider choices, progress cues, and a skip path.
    let page = app
        .clone()
        .oneshot(get("/onboarding", Some(&cookie)))
        .await
        .unwrap();
    assert_eq!(page.status(), StatusCode::OK);
    let html = body(page).await;
    assert!(html.contains("Step 1 of 3"), "{html}");
    assert!(html.contains("Let’s connect your AI"), "{html}");
    assert!(html.contains("ChatGPT"), "{html}");
    assert!(html.contains("Claude"), "{html}");
    assert!(html.contains("API key"), "{html}");
    assert!(
        html.contains("href=\"/settings/authorise-codex?onboarding=1\""),
        "{html}"
    );
    assert!(
        html.contains("href=\"/settings/authorise-claude?onboarding=1\""),
        "{html}"
    );
    assert!(html.contains("href=\"/onboarding/api-key\""), "{html}");
    assert!(
        html.contains("action=\"/onboarding/skip\""),
        "skip path: {html}"
    );
    assert!(html.contains("data-auth-popup"), "{html}");

    // The first visit to the library goes to the guide while it is unanswered.
    let home = app.clone().oneshot(get("/", Some(&cookie))).await.unwrap();
    assert_eq!(home.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&home), "/onboarding");
    assert_eq!(
        ai_onboarding_state(&db, &user_id(&db, "alice").await)
            .await
            .unwrap(),
        None
    );

    // Signed-out visitors still go through sign-in, remembering /onboarding.
    let signed_out = app.clone().oneshot(get("/onboarding", None)).await.unwrap();
    assert_eq!(signed_out.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&signed_out), "/login?next=/onboarding");
}

#[tokio::test]
async fn skipping_sticks_per_account_and_opens_the_library_with_a_notice() {
    let (state, app, alice, _) = fresh_account().await;
    let (bob_id, bob) = bob_account(&state, &app).await;
    let alice_id = user_id(&state.db, "alice").await;

    let skipped = app
        .clone()
        .oneshot(post("/onboarding/skip", Some(&alice), ""))
        .await
        .unwrap();
    assert_eq!(skipped.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&skipped), "/");
    assert_eq!(
        flash_cookie(&skipped).as_deref(),
        Some("recipe_flash=onboarding_skipped")
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        Some(AI_ONBOARDING_SKIPPED)
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &bob_id).await.unwrap(),
        None,
        "another account is not answered by alice's skip"
    );

    // Back at the library: the notice rides in the flash cookie, not the URL.
    let home = app
        .clone()
        .oneshot(get(
            "/",
            Some(&format!("{alice}; recipe_flash=onboarding_skipped")),
        ))
        .await
        .unwrap();
    assert_eq!(home.status(), StatusCode::OK);
    let html = body(home).await;
    assert!(html.contains("Recipes"), "{html}");
    assert!(
        html.contains("No problem — you can connect an AI provider anytime in Settings."),
        "{html}"
    );
    assert!(!html.contains("?onboarding"));

    // Alice is no longer prompted; bob still lands in the guide.
    let again = app.clone().oneshot(get("/", Some(&alice))).await.unwrap();
    assert_eq!(again.status(), StatusCode::OK);
    let bob_home = app.clone().oneshot(get("/", Some(&bob))).await.unwrap();
    assert_eq!(bob_home.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&bob_home), "/onboarding");
}

#[tokio::test]
async fn completing_and_restarting_the_guide_from_settings() {
    let (state, app, alice, alice_id) = fresh_account().await;

    let complete = app
        .clone()
        .oneshot(post("/onboarding/complete", Some(&alice), ""))
        .await
        .unwrap();
    assert_eq!(complete.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&complete), "/");
    assert_eq!(
        flash_cookie(&complete).as_deref(),
        Some("recipe_flash=onboarding_completed")
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        Some(AI_ONBOARDING_COMPLETED)
    );
    let home = app
        .clone()
        .oneshot(get(
            "/",
            Some(&format!("{alice}; recipe_flash=onboarding_completed")),
        ))
        .await
        .unwrap();
    assert_eq!(home.status(), StatusCode::OK);
    assert!(body(home).await.contains("You’re all set. Happy cooking."));

    // Settings offers a way to reopen the guide; the skipped label resumes.
    let settings = app
        .clone()
        .oneshot(get("/settings", Some(&alice)))
        .await
        .unwrap();
    let html = body(settings).await;
    assert!(
        html.find("id=\"settings-ai\"").unwrap()
            < html
                .find("action=\"/settings/onboarding/restart\"")
                .unwrap(),
        "the guide button sits inside the AI tray: {html}"
    );
    assert!(
        html.contains("action=\"/settings/onboarding/restart\""),
        "{html}"
    );
    assert!(html.contains("Open AI setup guide"), "{html}");

    let restarted = app
        .clone()
        .oneshot(post("/settings/onboarding/restart", Some(&alice), ""))
        .await
        .unwrap();
    assert_eq!(restarted.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&restarted), "/onboarding");
    assert_eq!(
        flash_cookie(&restarted).as_deref(),
        Some("recipe_flash=onboarding_restarted")
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        None
    );
    let guide = app
        .clone()
        .oneshot(get(
            "/onboarding",
            Some(&format!("{alice}; recipe_flash=onboarding_restarted")),
        ))
        .await
        .unwrap();
    assert_eq!(guide.status(), StatusCode::OK);
    let html = body(guide).await;
    assert!(
        html.contains("Let&#39;s get your AI connected. Choose a provider below."),
        "{html}"
    );
    // With the guide unanswered again, the first library visit prompts.
    let home = app.clone().oneshot(get("/", Some(&alice))).await.unwrap();
    assert_eq!(home.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&home), "/onboarding");
}

#[tokio::test]
async fn already_configured_accounts_are_never_blocked_by_the_guide() {
    let (state, app, alice, alice_id) = fresh_account().await;
    let credential = json!({"type":"oauth","access":"a","refresh":"r","expires":1});
    store_pi_credential(&state.db, &alice_id, CODEX_PI_PROVIDER, &credential)
        .await
        .unwrap();
    // No onboarding answer at all: a configured account still opens its library.
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        None
    );
    let home = app.clone().oneshot(get("/", Some(&alice))).await.unwrap();
    assert_eq!(home.status(), StatusCode::OK);
    assert!(body(home).await.contains("Recipes"));

    // Settings labels the guide as reopenable instead of continue-able.
    let html = body(
        app.clone()
            .oneshot(get("/settings", Some(&alice)))
            .await
            .unwrap(),
    )
    .await;
    assert!(html.contains("Reopen AI setup guide"), "{html}");
}

#[tokio::test]
async fn api_key_onboarding_connects_provider_and_returns_to_success() {
    let (state, app, alice, alice_id) = fresh_account().await;
    let raw_key = "AIza-secret-key-1234";

    let form_page = app
        .clone()
        .oneshot(get("/onboarding/api-key", Some(&alice)))
        .await
        .unwrap();
    assert_eq!(form_page.status(), StatusCode::OK);
    let html = body(form_page).await;
    assert!(html.contains("Step 2 of 3"), "{html}");
    assert!(html.contains("action=\"/onboarding/endpoint\""), "{html}");
    assert!(html.contains("name=\"api_key\""), "{html}");
    // The key field is never prefilled.
    assert!(!html.contains("value=\"AIza"), "{html}");

    let connected = app
        .clone()
        .oneshot(post(
            "/onboarding/endpoint",
            Some(&alice),
            &format!("provider=google&api_key={raw_key}"),
        ))
        .await
        .unwrap();
    assert_eq!(connected.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&connected), "/onboarding");
    assert_eq!(
        flash_cookie(&connected).as_deref(),
        Some("recipe_flash=onboarding_key_added")
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        Some(AI_ONBOARDING_COMPLETED)
    );
    let endpoints = list_endpoints(&state.db, &alice_id).await.unwrap();
    assert_eq!(endpoints.len(), 1);
    let endpoint = &endpoints[0];
    assert_eq!(endpoint.name, "Google Gemini");
    assert_eq!(endpoint.spec, "google");
    assert_eq!(endpoint.api_key, raw_key);
    assert_eq!(
        ai_provider(&state.db, &alice_id).await.unwrap(),
        endpoint.id
    );

    let success = app
        .clone()
        .oneshot(get(
            "/onboarding",
            Some(&format!("{alice}; recipe_flash=onboarding_key_added")),
        ))
        .await
        .unwrap();
    assert_eq!(success.status(), StatusCode::OK);
    let html = body(success).await;
    assert!(html.contains("Step 3 of 3"), "{html}");
    assert!(html.contains("Your provider is ready to cook"), "{html}");
    assert!(html.contains("Start cooking"), "{html}");
    assert!(html.contains("action=\"/onboarding/complete\""), "{html}");
    assert!(html.contains("Google Gemini"), "{html}");
    assert!(
        !html.contains(raw_key),
        "the raw API key must never reach the page: {html}"
    );

    // Settings shows only the masked tail.
    let settings = body(
        app.clone()
            .oneshot(get("/settings", Some(&alice)))
            .await
            .unwrap(),
    )
    .await;
    assert!(settings.contains("••••1234"), "{settings}");
    assert!(!settings.contains(raw_key), "{settings}");
}

#[tokio::test]
async fn api_key_onboarding_accepts_custom_servers_and_rechecks_errors_safely() {
    let (state, app, alice, alice_id) = fresh_account().await;

    // A validation error re-renders the step with its non-secret values kept
    // and never echoes the pasted key.
    let invalid = app
        .clone()
        .oneshot(post(
            "/onboarding/endpoint",
            Some(&alice),
            "provider=custom-openai&base_url=ftp%3A%2F%2Fbad&model=llama3.3&api_key=sk-never-echo",
        ))
        .await
        .unwrap();
    assert_eq!(invalid.status(), StatusCode::OK);
    let html = body(invalid).await;
    assert!(html.contains("Step 2 of 3"), "{html}");
    assert!(html.contains("Server URL must be a web address"), "{html}");
    assert!(html.contains("value=\"ftp://bad\""), "{html}");
    assert!(html.contains("value=\"llama3.3\""), "{html}");
    assert!(!html.contains("sk-never-echo"), "{html}");
    assert!(
        list_endpoints(&state.db, &alice_id)
            .await
            .unwrap()
            .is_empty()
    );

    // A custom OpenAI-compatible server may have no key at all.
    let connected = app
        .clone()
        .oneshot(post(
            "/onboarding/endpoint",
            Some(&alice),
            "provider=custom-openai&base_url=http%3A%2F%2Follama%3A11434%2Fv1%2F&model=llama3.3&api_key=",
        ))
        .await
        .unwrap();
    assert_eq!(connected.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&connected), "/onboarding");
    let endpoints = list_endpoints(&state.db, &alice_id).await.unwrap();
    assert_eq!(endpoints.len(), 1);
    assert_eq!(endpoints[0].spec, "openai-compatible");
    assert_eq!(endpoints[0].base_url, "http://ollama:11434/v1");
    assert_eq!(endpoints[0].model, "llama3.3");
    assert_eq!(endpoints[0].api_key, "");
    assert_eq!(
        ai_provider(&state.db, &alice_id).await.unwrap(),
        endpoints[0].id
    );
}

#[tokio::test]
async fn htmx_api_key_connect_returns_whole_page_with_flash() {
    let (state, app, alice, alice_id) = fresh_account().await;
    let response = app
        .clone()
        .oneshot(post_with(
            "/onboarding/endpoint",
            Some(&alice),
            "provider=openai&api_key=sk-htmx-123456",
            &[("hx-request", "true")],
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(
        header(&response, "hx-redirect").as_deref(),
        Some("/onboarding")
    );
    assert_eq!(
        flash_cookie(&response).as_deref(),
        Some("recipe_flash=onboarding_key_added")
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        Some(AI_ONBOARDING_COMPLETED)
    );
    assert_eq!(
        ai_provider(&state.db, &alice_id).await.unwrap(),
        list_endpoints(&state.db, &alice_id).await.unwrap()[0].id
    );
}

#[tokio::test]
async fn claude_authorisation_preserves_the_onboarding_step_and_context() {
    let (state, app, alice, alice_id) = fresh_account().await;
    state.claude_flows.lock().insert(
        "flow".into(),
        ClaudeFlow {
            user_id: alice_id.clone(),
            url: "https://claude.example/authorize".into(),
            verifier: "verifier".into(),
            created: Instant::now(),
            onboarding: true,
        },
    );

    // A failed exchange stays on the onboarding-flavoured page and keeps the flow.
    let failed = app
        .clone()
        .oneshot(post(
            "/settings/authorise-claude",
            Some(&alice),
            "flow_id=flow&code=not-a-real-code&onboarding=1",
        ))
        .await
        .unwrap();
    assert_eq!(failed.status(), StatusCode::OK);
    let html = body(failed).await;
    assert!(html.contains("Step 2 of 3"), "{html}");
    assert!(
        html.contains("name=\"onboarding\" value=\"1\""),
        "the context survives a retry: {html}"
    );
    assert!(html.contains("href=\"/onboarding\""), "{html}");
    assert!(html.contains("class=\"error\""), "{html}");
    assert!(state.claude_flows.lock().contains_key("flow"));

    // An empty paste returns to the onboarding step with a flash error.
    let empty = app
        .clone()
        .oneshot(post(
            "/settings/authorise-claude",
            Some(&alice),
            "flow_id=flow&code=&onboarding=1",
        ))
        .await
        .unwrap();
    assert_eq!(empty.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&empty), "/onboarding");
    assert_eq!(
        flash_cookie(&empty).as_deref(),
        Some("recipe_flash=claude_code_missing")
    );
    assert!(state.claude_flows.lock().contains_key("flow"));

    // The guide words that flash error under the heading.
    let guide = body(
        app.clone()
            .oneshot(get(
                "/onboarding",
                Some(&format!("{alice}; recipe_flash=claude_code_missing")),
            ))
            .await
            .unwrap(),
    )
    .await;
    assert!(
        guide.contains("Paste the code Claude showed you."),
        "{guide}"
    );

    // An htmx form also gets a whole-page redirect plus the flash.
    let htmx = app
        .clone()
        .oneshot(post_with(
            "/settings/authorise-claude",
            Some(&alice),
            "flow_id=flow&code=&onboarding=1",
            &[("hx-request", "true")],
        ))
        .await
        .unwrap();
    assert_eq!(htmx.status(), StatusCode::OK);
    assert_eq!(header(&htmx, "hx-redirect").as_deref(), Some("/onboarding"));
    assert_eq!(
        flash_cookie(&htmx).as_deref(),
        Some("recipe_flash=claude_code_missing")
    );

    // A missing flow with onboarding context returns to the guide as expired.
    let expired = app
        .clone()
        .oneshot(post(
            "/settings/authorise-claude",
            Some(&alice),
            "flow_id=missing&code=abc&onboarding=1",
        ))
        .await
        .unwrap();
    assert_eq!(expired.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&expired), "/onboarding");
    assert_eq!(
        flash_cookie(&expired).as_deref(),
        Some("recipe_flash=claude_expired")
    );
}

#[tokio::test]
async fn failed_claude_exchange_keeps_settings_behaviour_without_onboarding_context() {
    let (state, app, alice, alice_id) = fresh_account().await;
    state.claude_flows.lock().insert(
        "flow".into(),
        ClaudeFlow {
            user_id: alice_id,
            url: "https://claude.example/authorize".into(),
            verifier: "verifier".into(),
            created: Instant::now(),
            onboarding: false,
        },
    );
    let response = app
        .clone()
        .oneshot(post(
            "/settings/authorise-claude",
            Some(&alice),
            "flow_id=flow&code=&onboarding=",
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&response), "/settings#settings-ai");
    assert_eq!(
        flash_cookie(&response).as_deref(),
        Some("recipe_flash=claude_code_missing")
    );
    assert!(state.claude_flows.lock().contains_key("flow"));
}

#[tokio::test]
async fn connecting_a_subscription_from_onboarding_activates_it_and_returns_there() {
    let (state, _app, _alice, alice_id) = fresh_account().await;
    let headers = HeaderMap::new();
    let response = finish_subscription_sign_in(
        &state,
        &alice_id,
        PROVIDER_CLAUDE,
        true,
        &headers,
        "onboarding_claude_connected",
        "claude_connected",
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&response), "/onboarding");
    assert_eq!(
        flash_cookie(&response).as_deref(),
        Some("recipe_flash=onboarding_claude_connected")
    );
    assert_eq!(
        ai_provider(&state.db, &alice_id).await.unwrap(),
        PROVIDER_CLAUDE
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        Some(AI_ONBOARDING_COMPLETED)
    );

    // An htmx request from the authorisation popup gets a whole-page redirect
    // plus the flash cookie, closing the popup cleanly.
    let state2 = state_for_fresh_user().await;
    let mut htmx = HeaderMap::new();
    htmx.insert("hx-request", "true".parse().unwrap());
    let response = finish_subscription_sign_in(
        &state2,
        &user_id(&state2.db, "alice").await,
        crate::PROVIDER_CODEX,
        true,
        &htmx,
        "onboarding_codex_connected",
        "codex_connected",
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(
        header(&response, "hx-redirect").as_deref(),
        Some("/onboarding")
    );
    assert_eq!(
        flash_cookie(&response).as_deref(),
        Some("recipe_flash=onboarding_codex_connected")
    );

    // The Settings context still finishes in the popup and returns to Settings.
    let state3 = state_for_fresh_user().await;
    let response = finish_subscription_sign_in(
        &state3,
        &user_id(&state3.db, "alice").await,
        PROVIDER_CLAUDE,
        false,
        &headers,
        "onboarding_claude_connected",
        "claude_connected",
    )
    .await
    .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&response), "/settings#settings-ai");
    assert_eq!(
        flash_cookie(&response).as_deref(),
        Some("recipe_flash=claude_connected")
    );
}

async fn state_for_fresh_user() -> Arc<AppState> {
    let s = state(database().await);
    add_user(&s.db, "alice", "secret-pass", "secret-pass")
        .await
        .unwrap();
    s
}

#[test]
fn onboarding_authorisation_templates_carry_their_return_context() {
    let codex = CodexAuthoriseTemplate {
        flow_id: "flow-1".into(),
        user_code: "CODE-1234".into(),
        verification_uri: "https://auth.openai.com/codex/device".into(),
        interval_seconds: 5,
        expires_seconds: 900,
        onboarding: true,
        failed: false,
        message: String::new(),
        notice: String::new(),
    }
    .render()
    .unwrap();
    assert!(codex.contains("Step 2 of 3"), "{codex}");
    assert!(
        codex.contains("data-auth-finish=\"/onboarding\""),
        "{codex}"
    );
    assert!(
        codex.contains("action=\"/settings/authorise-codex/check/flow-1?onboarding=1\""),
        "{codex}"
    );
    assert!(codex.contains("href=\"/onboarding\""), "{codex}");
    assert!(
        codex.contains("href=\"/settings/authorise-codex?onboarding=1\""),
        "{codex}"
    );

    let settings_codex = CodexAuthoriseTemplate {
        flow_id: "flow-2".into(),
        user_code: "CODE-5678".into(),
        verification_uri: "https://auth.openai.com/codex/device".into(),
        interval_seconds: 5,
        expires_seconds: 900,
        onboarding: false,
        failed: false,
        message: String::new(),
        notice: String::new(),
    }
    .render()
    .unwrap();
    assert!(
        !settings_codex.contains("data-auth-finish"),
        "{settings_codex}"
    );
    assert!(
        settings_codex.contains("href=\"/settings\""),
        "{settings_codex}"
    );

    let claude = ClaudeAuthoriseTemplate {
        flow_id: "flow-3".into(),
        url: "https://claude.example/authorize".into(),
        expires_minutes: 15,
        error: String::new(),
        onboarding: true,
    }
    .render()
    .unwrap();
    assert!(claude.contains("Step 2 of 3"), "{claude}");
    assert!(
        claude.contains("name=\"onboarding\" value=\"1\""),
        "{claude}"
    );
    assert!(claude.contains("href=\"/onboarding\""), "{claude}");

    let settings_claude = ClaudeAuthoriseTemplate {
        flow_id: "flow-4".into(),
        url: "https://claude.example/authorize".into(),
        expires_minutes: 15,
        error: String::new(),
        onboarding: false,
    }
    .render()
    .unwrap();
    assert!(
        !settings_claude.contains("name=\"onboarding\""),
        "{settings_claude}"
    );
    assert!(
        settings_claude.contains("href=\"/settings\""),
        "{settings_claude}"
    );
}

#[tokio::test]
async fn codex_manual_check_handles_expired_unknown_and_foreign_flows() {
    let (state, app, alice, alice_id) = fresh_account().await;
    let (bob_id, bob) = bob_account(&state, &app).await;

    // A live flow owned by alice cannot be checked by bob.
    state.codex_flows.lock().insert(
        "alice-flow".into(),
        CodexFlow {
            user_id: alice_id.clone(),
            device_auth_id: "device".into(),
            user_code: "CODE-1234".into(),
            verification_uri: "https://auth.openai.com/codex/device".into(),
            interval_seconds: 5,
            expires_at: Utc::now().timestamp() + 600,
            onboarding: true,
        },
    );
    let foreign = app
        .clone()
        .oneshot(post(
            "/settings/authorise-codex/check/alice-flow?onboarding=1",
            Some(&bob),
            "",
        ))
        .await
        .unwrap();
    assert_eq!(foreign.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&foreign), "/settings/authorise-codex?onboarding=1");
    assert!(
        state.codex_flows.lock().contains_key("alice-flow"),
        "bob's check must not consume alice's flow"
    );
    let _ = bob_id;

    // An expired flow renders the failure state in the onboarding context.
    state.codex_flows.lock().insert(
        "expired-flow".into(),
        CodexFlow {
            user_id: alice_id,
            device_auth_id: "device".into(),
            user_code: "CODE-9999".into(),
            verification_uri: "https://auth.openai.com/codex/device".into(),
            interval_seconds: 5,
            expires_at: Utc::now().timestamp() - 1,
            onboarding: true,
        },
    );
    let expired = app
        .clone()
        .oneshot(post(
            "/settings/authorise-codex/check/expired-flow?onboarding=1",
            Some(&alice),
            "",
        ))
        .await
        .unwrap();
    assert_eq!(expired.status(), StatusCode::OK);
    let html = body(expired).await;
    assert!(html.contains("Authorisation incomplete"), "{html}");
    assert!(html.contains("This sign-in code expired"), "{html}");
    assert!(html.contains("Back to AI setup"), "{html}");
    assert!(
        html.contains("href=\"/settings/authorise-codex?onboarding=1\""),
        "{html}"
    );
    assert!(!state.codex_flows.lock().contains_key("expired-flow"));

    // An unknown flow checked over htmx loads the start page whole.
    let unknown = app
        .clone()
        .oneshot(post_with(
            "/settings/authorise-codex/check/missing?onboarding=1",
            Some(&alice),
            "",
            &[("hx-request", "true")],
        ))
        .await
        .unwrap();
    assert_eq!(unknown.status(), StatusCode::OK);
    assert_eq!(
        header(&unknown, "hx-redirect").as_deref(),
        Some("/settings/authorise-codex?onboarding=1")
    );
}

#[tokio::test]
async fn first_sign_in_starts_onboarding_but_local_deep_links_are_kept() {
    let db = database().await;
    let state = state(db);
    let app = routes(state.clone());
    let bob_id = add_user(&state.db, "bob", "bob-secret", "bob-secret")
        .await
        .unwrap();
    assert_eq!(ai_onboarding_state(&state.db, &bob_id).await.unwrap(), None);

    let response = app
        .clone()
        .oneshot(post(
            "/login",
            None,
            "username=bob&password=bob-secret&next=",
        ))
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&response), "/onboarding");
    assert_eq!(
        ai_onboarding_state(&state.db, &bob_id).await.unwrap(),
        None,
        "signing in does not answer the guide for the cook"
    );

    let deep = app
        .clone()
        .oneshot(post(
            "/login",
            None,
            "username=bob&password=bob-secret&next=%2Frecipes%2Fmissing",
        ))
        .await
        .unwrap();
    assert_eq!(deep.status(), StatusCode::SEE_OTHER);
    assert_eq!(location(&deep), "/recipes/missing");
}

#[tokio::test]
async fn onboarding_mutations_refuse_cross_origin_and_stay_account_scoped() {
    let (state, app, alice, alice_id) = fresh_account().await;
    let (bob_id, bob) = bob_account(&state, &app).await;

    // Cross-origin skip and key connect are refused and change nothing.
    let cross_skip = app
        .clone()
        .oneshot(post_with(
            "/onboarding/skip",
            Some(&alice),
            "",
            &[("sec-fetch-site", "cross-site")],
        ))
        .await
        .unwrap();
    assert_eq!(cross_skip.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        None
    );

    let cross_key = app
        .clone()
        .oneshot(post_with(
            "/onboarding/endpoint",
            Some(&bob),
            "provider=openai&api_key=sk-cross-origin",
            &[("sec-fetch-site", "cross-site")],
        ))
        .await
        .unwrap();
    assert_eq!(cross_key.status(), StatusCode::FORBIDDEN);
    assert!(list_endpoints(&state.db, &bob_id).await.unwrap().is_empty());
    assert_eq!(
        app_setting(&state.db, &bob_id, "ai_provider")
            .await
            .unwrap(),
        None
    );

    // Bob's own connect only touches bob's endpoint and provider.
    let connected = app
        .clone()
        .oneshot(post(
            "/onboarding/endpoint",
            Some(&bob),
            "provider=openai&api_key=sk-bob-123456",
        ))
        .await
        .unwrap();
    assert_eq!(connected.status(), StatusCode::SEE_OTHER);
    let bob_endpoint = find_endpoint(
        &state.db,
        &bob_id,
        &ai_provider(&state.db, &bob_id).await.unwrap(),
    )
    .await
    .unwrap()
    .unwrap();
    assert_eq!(bob_endpoint.api_key, "sk-bob-123456");
    assert!(
        list_endpoints(&state.db, &alice_id)
            .await
            .unwrap()
            .is_empty()
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &alice_id).await.unwrap(),
        None
    );
    assert_eq!(
        ai_onboarding_state(&state.db, &bob_id).await.unwrap(),
        Some(AI_ONBOARDING_COMPLETED)
    );

    // A settings-page label follows the skipped state.
    set_ai_onboarding_state(&state.db, &alice_id, AI_ONBOARDING_SKIPPED)
        .await
        .unwrap();
    let html = body(
        app.clone()
            .oneshot(get("/settings", Some(&alice)))
            .await
            .unwrap(),
    )
    .await;
    assert!(html.contains("Continue AI setup"), "{html}");
}
