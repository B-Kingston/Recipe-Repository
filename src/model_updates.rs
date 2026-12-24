//! Once a day, looks on models.dev for a newer model of the line each account
//! writes with, and notes it for the library page. The requests carry nothing
//! about any account. Pi is only updated by rebuilding the app, so a model its
//! list does not have yet is reported only when a newer Pi release exists.

use std::{collections::HashMap, sync::Arc, time::Duration};

use axum::{extract::State, response::Redirect};
use serde::{Deserialize, Serialize};
use tracing::{info, warn};

use crate::{
    ANTHROPIC_SPEC, AppState, AuthUser, CLAUDE_PI_PROVIDER, CODEX_PI_PROVIDER, Endpoint,
    ModelSource, OPENAI_SPEC, Result, ai_account, ai_provider, app_setting, discover_models,
    endpoint_has_web_search, endpoint_model, find_endpoint, pi_provider_for, selected_claude_model,
    selected_model, set_app_setting,
};

const CATALOG_URL: &str = "https://models.dev/api.json";
const PI_LATEST_URL: &str = "https://registry.npmjs.org/@earendil-works/pi-coding-agent/latest";
const PI_PACKAGE: &str = "node_modules/@earendil-works/pi-coding-agent/package.json";
/// app_settings keys: the last finding, and the model the cook dismissed.
const FOUND_SETTING: &str = "model_update";
const DISMISSED_SETTING: &str = "model_update_dismissed";

/// models.dev, by provider id; only the fields compared are read.
pub(crate) type Catalog = HashMap<String, Provider>;

#[derive(Deserialize)]
pub(crate) struct Provider {
    models: HashMap<String, Model>,
}

#[derive(Deserialize)]
struct Model {
    family: Option<String>,
    release_date: Option<String>,
    status: Option<String>,
    #[serde(default)]
    tool_call: bool,
}

/// A newer model, as stored and as the library page shows it.
#[derive(Serialize, Deserialize)]
pub(crate) struct Update {
    pub(crate) current: String,
    pub(crate) newer: String,
    /// Pi does not list `newer` yet and has a newer release, so the app needs
    /// rebuilding before the model can be chosen.
    pub(crate) rebuild: bool,
}

/// An id without its version numbers, so `claude-opus-5-6` matches
/// `claude-opus-5-5` but `gpt-6-luna-healthcare` does not match `gpt-6-luna`.
fn shape(id: &str) -> String {
    id.split(['-', '.'])
        .filter(|part| !part.chars().all(|c| c.is_ascii_digit()))
        .collect::<Vec<_>>()
        .join("-")
}

/// The latest released model of `current`'s line that is newer than it.
pub(crate) fn newer_model(catalog: &Catalog, provider: &str, current: &str) -> Option<String> {
    let models = &catalog.get(provider)?.models;
    let mine = models.get(current)?;
    let (family, released) = (mine.family.as_ref()?, mine.release_date.as_ref()?);
    models
        .iter()
        .filter(|(id, model)| {
            model.family.as_ref() == Some(family)
                && model.release_date.as_ref() > Some(released)
                && model.status.is_none()
                && model.tool_call
                && shape(id) == shape(current)
        })
        .max_by_key(|(id, model)| (&model.release_date, *id))
        .map(|(id, _)| id.clone())
}

/// What an account writes recipes with: the models.dev provider, the model,
/// and where Pi or the endpoint lists its models. None for another account's
/// shared setup and for servers models.dev cannot know about.
struct Active {
    provider: &'static str,
    model: String,
    pi_provider: Option<&'static str>,
    endpoint: Option<Endpoint>,
}

async fn active(state: &AppState, user_id: &str) -> Result<Option<Active>> {
    if ai_account(&state.db, user_id).await? != user_id {
        return Ok(None);
    }
    let chosen = ai_provider(&state.db, user_id).await?;
    if let Some(pi_provider) = pi_provider_for(&chosen) {
        let (provider, model) = if pi_provider == CLAUDE_PI_PROVIDER {
            (
                "anthropic",
                selected_claude_model(&state.db, user_id).await?,
            )
        } else {
            debug_assert_eq!(pi_provider, CODEX_PI_PROVIDER);
            (
                "openai",
                selected_model(&state.db, user_id, &state.model).await?,
            )
        };
        return Ok(Some(Active {
            provider,
            model,
            pi_provider: Some(pi_provider),
            endpoint: None,
        }));
    }
    let Some(endpoint) = find_endpoint(&state.db, user_id, &chosen).await? else {
        return Ok(None);
    };
    let native = endpoint_has_web_search(&endpoint.spec, &endpoint.base_url);
    let provider = match endpoint.spec.as_str() {
        OPENAI_SPEC if native => "openai",
        ANTHROPIC_SPEC if native => "anthropic",
        "google" => "google",
        "mistral" => "mistral",
        "xai" => "xai",
        "deepseek" => "deepseek",
        "openrouter" => "openrouter",
        "groq" => "groq",
        "together" => "togetherai",
        "fireworks" => "fireworks-ai",
        "cerebras" => "cerebras",
        _ => return Ok(None),
    };
    Ok(Some(Active {
        provider,
        model: endpoint_model(&endpoint),
        pi_provider: None,
        endpoint: Some(endpoint),
    }))
}

async fn check_account(
    state: &AppState,
    user_id: &str,
    catalog: &Catalog,
    pi_outdated: bool,
) -> Result<()> {
    let mut found = String::new();
    if let Some(active) = active(state, user_id).await?
        && let Some(newer) = newer_model(catalog, active.provider, &active.model)
    {
        let source = match (&active.endpoint, active.pi_provider) {
            (Some(endpoint), _) => ModelSource::Endpoint(endpoint),
            (None, Some(pi_provider)) => ModelSource::Subscription {
                user_id,
                pi_provider,
            },
            (None, None) => return Ok(()),
        };
        let listed = discover_models(state, &source).await.contains(&newer);
        // OpenAI and Anthropic endpoints list their own models, so Pi's
        // version has no part in what they offer.
        let rebuild = !listed
            && pi_outdated
            && !matches!(&active.endpoint, Some(e) if e.spec == OPENAI_SPEC || e.spec == ANTHROPIC_SPEC);
        if listed || rebuild {
            let update = Update {
                current: active.model,
                newer,
                rebuild,
            };
            found = serde_json::to_string(&update).unwrap_or_default();
        }
    }
    set_app_setting(&state.db, user_id, FOUND_SETTING, &found).await
}

/// The finding to show `user_id`: still about the model in use, and not
/// dismissed.
pub(crate) async fn pending(state: &AppState, user_id: &str) -> Result<Option<Update>> {
    let Some(update) = app_setting(&state.db, user_id, FOUND_SETTING)
        .await?
        .and_then(|found| serde_json::from_str::<Update>(&found).ok())
    else {
        return Ok(None);
    };
    let dismissed = app_setting(&state.db, user_id, DISMISSED_SETTING).await?;
    let current = active(state, user_id).await?.map(|active| active.model);
    Ok(
        (dismissed.as_ref() != Some(&update.newer) && current.as_ref() == Some(&update.current))
            .then_some(update),
    )
}

/// Hides the notice until a newer model than this one appears.
pub(crate) async fn dismiss(
    State(state): State<Arc<AppState>>,
    user: AuthUser,
) -> Result<Redirect> {
    if let Some(update) = pending(&state, &user.id).await? {
        set_app_setting(&state.db, &user.id, DISMISSED_SETTING, &update.newer).await?;
    }
    Ok(Redirect::to("/"))
}

async fn get_json<T: serde::de::DeserializeOwned>(
    client: &reqwest::Client,
    url: &str,
) -> std::result::Result<T, String> {
    let response = client
        .get(url)
        .send()
        .await
        .and_then(reqwest::Response::error_for_status)
        .map_err(|error| error.to_string())?;
    let body = response.bytes().await.map_err(|error| error.to_string())?;
    serde_json::from_slice(&body).map_err(|error| error.to_string())
}

#[derive(Deserialize)]
struct Package {
    version: String,
}

/// Whether npm has another Pi release than the one built into this app.
/// Unknown counts as not, so nobody is told to rebuild for nothing.
async fn pi_outdated(client: &reqwest::Client) -> bool {
    let running = std::fs::read(PI_PACKAGE)
        .ok()
        .and_then(|bytes| serde_json::from_slice::<Package>(&bytes).ok());
    match (running, get_json::<Package>(client, PI_LATEST_URL).await) {
        (Some(running), Ok(latest)) => running.version != latest.version,
        _ => false,
    }
}

async fn check(state: &AppState) -> std::result::Result<(), String> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(60))
        .user_agent("recipe-repository")
        .build()
        .map_err(|error| error.to_string())?;
    let catalog: Catalog = get_json(&client, CATALOG_URL).await?;
    let outdated = pi_outdated(&client).await;
    let users: Vec<(String,)> = sqlx::query_as("SELECT id FROM users")
        .fetch_all(&state.db)
        .await
        .map_err(|error| error.to_string())?;
    for (user_id,) in &users {
        if let Err(error) = check_account(state, user_id, &catalog, outdated).await {
            warn!(%error, "Newer-model check failed for an account");
        }
    }
    info!(pi_outdated = outdated, "Checked for newer models");
    Ok(())
}

/// Checks at startup and then daily.
pub(crate) async fn watch(state: Arc<AppState>) {
    let mut daily = tokio::time::interval(Duration::from_secs(24 * 60 * 60));
    loop {
        daily.tick().await;
        if let Err(error) = check(&state).await {
            warn!(%error, "Newer-model check could not run");
        }
    }
}
