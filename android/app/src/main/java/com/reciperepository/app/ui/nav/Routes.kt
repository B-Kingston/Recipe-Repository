package com.reciperepository.app.ui.nav

import kotlinx.serialization.Serializable

/** The library (start destination). */
@Serializable
data object Library

@Serializable
data class Recipe(val id: String)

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
