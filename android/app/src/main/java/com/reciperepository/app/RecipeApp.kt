package com.reciperepository.app

import android.app.Application

class RecipeApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this).also { it.startUp() }
    }
}
