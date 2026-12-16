package com.reciperepository.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.R
import com.reciperepository.app.ai.flow.AiSetup
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.ui.components.PlateGlyph
import com.reciperepository.app.ui.components.speckleBackground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Whether the library sits behind the full-screen onboarding gate. */
sealed interface OnboardingGateState {
    data object Loading : OnboardingGateState

    data object Show : OnboardingGateState

    data object Hidden : OnboardingGateState
}

/**
 * Decides once at process start whether the first-run AI setup guide opens.
 *
 * The guide appears only when onboarding has never been seen AND no provider is
 * configured. If a provider is already connected (an existing install, or one
 * whose process died on the success step), onboarding is marked done and the
 * library opens directly, so no one is walked through a setup they finished.
 * A skipped or completed onboarding stays dismissed until Settings reopens it.
 */
class OnboardingGateViewModel(
    private val setup: AiSetup,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<OnboardingGateState>(OnboardingGateState.Loading)
    val state: StateFlow<OnboardingGateState> = _state.asStateFlow()

    init {
        viewModelScope.launch { _state.value = resolve() }
    }

    /** Returns to the library after the guide was finished or dismissed. */
    fun onboardingFinished() {
        _state.value = OnboardingGateState.Hidden
    }

    private suspend fun resolve(): OnboardingGateState = try {
        if (settings.aiOnboardingDone()) {
            OnboardingGateState.Hidden
        } else {
            val snapshot = setup.snapshot()
            if (snapshot.hasConnectedProvider()) {
                try {
                    settings.setAiOnboardingDone(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Still open the library; a connected provider is enough to skip setup.
                }
                OnboardingGateState.Hidden
            } else {
                OnboardingGateState.Show
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Never let a preference or storage hiccup block the library.
        OnboardingGateState.Hidden
    }
}

/** A calm enamel plate while the saved setup is read, so the library never flashes first. */
@Composable
internal fun OnboardingWaiting(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.onboarding_loading)
    val brand = stringResource(R.string.app_name)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .speckleBackground()
            .clearAndSetSemantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        PlateGlyph(
            title = brand,
            plateName = brand,
            size = 132.dp,
            contentDescription = null,
        )
    }
}
