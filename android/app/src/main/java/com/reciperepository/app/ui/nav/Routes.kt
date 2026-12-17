package com.reciperepository.app.ui.nav

import kotlinx.serialization.Serializable

/** The library (start destination). */
@Serializable
data object Library

/**
 * A recipe page. A library card also passes its [title] and dish [photo] file
 * name, so the page shows its hero (the shared plate's target) before Room answers.
 */
@Serializable
data class Recipe(val id: String, val title: String = "", val photo: String? = null)

@Serializable
data class EditRecipe(val id: String)

@Serializable
data class Versions(val recipeId: String)

@Serializable
data class Notes(val recipeId: String)

/** Add screen; [sharedText] carries an Android ACTION_SEND payload when present. */
@Serializable
data class AddRecipe(val sharedText: String? = null)

@Serializable
data class Draft(val id: String)

@Serializable
data class ImportRun(val id: String)

@Serializable
data object Settings

/** Settings → Library data: export the library to a JSON file or import one. */
@Serializable
data object LibraryData

/** Settings → Sync: link to the self-hosted or cloud hub. */
@Serializable
data object Sync

/** Settings → AI setup guide: reopens the guided provider onboarding. */
@Serializable
data object AiGuide
