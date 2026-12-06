package com.reciperepository.app

import android.content.Context

/**
 * Manual dependency injection for the whole app.
 *
 * TODO: repositories to add here as work packages land:
 *  - RecipeRepository, DraftRepository, VersionRepository
 *  - ChatRepository, NoteRepository
 *  - SettingsRepository, SecretStore
 *  - AiClient / provider catalogue, WebSearchClient
 *  - Media importer, speech-to-text and OCR services
 *  - Search repository (FTS) and folder repository
 */
class AppContainer(@Suppress("unused") private val context: Context)
