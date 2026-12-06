package com.reciperepository.app.ui

import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.toAppError
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.GENERIC_FAILURE

/** What a screen tells the cook about a failure: the error's own wording, never internal detail. */
fun Throwable.userMessage(): String = when (this) {
    is AppError -> userMessage
    is DataError -> toAppError().userMessage
    else -> GENERIC_FAILURE
}
