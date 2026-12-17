package com.reciperepository.app.ui.sync

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.reciperepository.app.data.db.LinkStateEntity
import com.reciperepository.app.sync.DeleteScope
import com.reciperepository.app.ui.theme.RecipeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SyncScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun fields() = SyncFields(
        serverAddress = TextFieldState(),
        serverUsername = TextFieldState(),
        serverPassword = TextFieldState(),
        cloudEmail = TextFieldState(),
        cloudCode = TextFieldState(),
        cloudPassphrase = TextFieldState(),
        newPassphrase = TextFieldState(),
        passphraseInput = TextFieldState(),
    )

    private fun cloudLink(
        devices: Int? = 1,
        hasPassphrase: Boolean? = false,
        conflictCount: Int = 0,
        lastError: String? = null,
    ) = LinkStateEntity(
        id = 1,
        hub = "cloud",
        hubUrl = "https://sync.example",
        lastRev = 4,
        lastSyncedAt = "2026-12-17T10:00:00.000000Z",
        lastError = lastError,
        conflictCount = conflictCount,
        devices = devices,
        hasPassphrase = hasPassphrase,
        notice = null,
    )

    @Test
    fun deleteSheetDefaultsToOneShowsGuardAtTwoAndResetsOnReopen() {
        val passphraseClicks = mutableListOf<String>()
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(
                    state = SyncUiState(loading = false, link = cloudLink(devices = 1, hasPassphrase = false)),
                    fields = fields(),
                    actions = SyncScreenActions(onOpenPassphrase = { passphraseClicks += "passphrase" }),
                )
            }
        }
        compose.onNodeWithTag("sync-delete").performClick()
        compose.onNodeWithText("Delete cloud").assertExists()
        compose.onNodeWithContentDescription("Unlink and delete cloud, selected, 1 of 3").assertExists()
        compose.onNodeWithContentDescription("Wipe this device only, not selected, 2 of 3").performClick()
        compose.onNodeWithText("Wipe this device").assertExists()
        compose.onNodeWithText(
            "This is the only device that can unlock your cloud recipes. Set a sync passphrase first.",
        ).assertExists()
        compose.onNodeWithTag("delete-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("delete-passphrase-link").performClick()
        compose.waitForIdle()
        assertTrue(passphraseClicks.isNotEmpty())
        compose.onNodeWithTag("sync-delete").performClick()
        compose.onNodeWithText("Delete cloud").assertExists()
        compose.onNodeWithContentDescription("Unlink and delete cloud, selected, 1 of 3").assertExists()
    }

    @Test
    fun deleteSheetEmitsChosenScopeAndStopThreeIsDestructive() {
        var chosen: DeleteScope? = null
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(
                    state = SyncUiState(
                        loading = false,
                        link = cloudLink(devices = 2, hasPassphrase = false),
                    ),
                    fields = fields(),
                    actions = SyncScreenActions(onDelete = { chosen = it }),
                )
            }
        }
        compose.onNodeWithTag("sync-delete").performClick()
        compose.onNodeWithContentDescription("Wipe this device and cloud, not selected, 3 of 3").performClick()
        compose.onNodeWithText("Wipe everything").assertExists()
        compose.onNodeWithText("Recipes on this device and in the cloud will be deleted.").assertExists()
        compose.onNodeWithTag("delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(DeleteScope.All, chosen)
    }

    @Test
    fun myServerHasNoDeleteControlAndHttpWarns() {
        val serverLink = LinkStateEntity(
            id = 1,
            hub = "server",
            hubUrl = "http://minibuntu:3000",
            lastRev = 2,
            lastSyncedAt = null,
            lastError = null,
            conflictCount = 0,
            devices = null,
            hasPassphrase = null,
            notice = null,
        )
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(
                    state = SyncUiState(loading = false, link = serverLink),
                    fields = fields(),
                    actions = SyncScreenActions(),
                )
            }
        }
        compose.onNodeWithText("This connection isn't encrypted").assertExists()
        compose.onNodeWithText("Sync now").assertExists()
        compose.onNodeWithText("Unlink").assertExists()
        assertTrue(compose.onAllNodesWithTag("sync-delete").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun cloudOptionIsHiddenWhenNoCloudHubIsConfigured() {
        var state by mutableStateOf(
            SyncUiState(loading = false, mode = SyncSetupMode.Off, cloudAvailable = false),
        )
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(state = state, fields = fields(), actions = SyncScreenActions())
            }
        }
        compose.onNodeWithTag("sync-mode-off").assertExists()
        compose.onNodeWithTag("sync-mode-server").assertExists()
        assertTrue(compose.onAllNodesWithTag("sync-mode-cloud").fetchSemanticsNodes().isEmpty())
        state = state.copy(cloudAvailable = true)
        compose.waitForIdle()
        compose.onNodeWithTag("sync-mode-cloud").assertExists()
    }

    @Test
    fun showKeyDialogHasWarningQrCopyAndPasteAlternative() {
        var copied = 0
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(
                    state = SyncUiState(
                        loading = false,
                        link = cloudLink(),
                        cloudAvailable = true,
                        keyDialog = true,
                        keyQr = "rrkey:1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                    ),
                    fields = fields(),
                    actions = SyncScreenActions(onKeyCopied = { copied += 1 }),
                )
            }
        }
        compose.onNodeWithText("Anyone who sees this code can read your cloud library. Keep it private.").assertExists()
        compose.onNodeWithContentDescription("Library key QR code").assertExists()
        compose.onNodeWithTag("sync-key-copy").performClick()
        compose.waitForIdle()
        assertEquals(1, copied)
    }

    @Test
    fun pasteKeyAlternativeAppearsOnCloudLinkSteps() {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(
                    state = SyncUiState(
                        loading = false,
                        mode = SyncSetupMode.Cloud,
                        cloudStep = CloudStep.NewLibrary,
                        cloudAvailable = true,
                    ),
                    fields = fields(),
                    actions = SyncScreenActions(),
                )
            }
        }
        compose.onNodeWithTag("sync-cloud-key-text").assertExists()
        compose.onNodeWithTag("sync-cloud-use-key").assertExists()
    }

    @Test
    fun statusLineShowsOfflineConflictCountAndCleartextWarningOnSetup() {
        var state by mutableStateOf(
            SyncUiState(
                loading = false,
                link = cloudLink(conflictCount = 2),
            ),
        )
        val fields = fields()
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(state = state, fields = fields, actions = SyncScreenActions())
            }
        }
        assertTrue(compose.onAllNodesWithText("2 conflicts").fetchSemanticsNodes().isNotEmpty())
        state = SyncUiState(loading = false, link = cloudLink(lastError = "Offline"))
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Offline").fetchSemanticsNodes().isNotEmpty())

        fields.serverAddress.edit { replace(0, length, "minibuntu:3000") }
        state = SyncUiState(loading = false, mode = SyncSetupMode.Server, serverUseHttps = false)
        compose.waitForIdle()
        compose.onNodeWithText("This connection isn't encrypted").assertExists()
        compose.onNodeWithTag("sync-server-code").assertExists()
        compose.onNodeWithTag("sync-server-link").assertExists()
        compose.onNodeWithText("Scan QR instead").assertExists()
        compose.onNodeWithTag("sync-server-password-toggle").performClick()
        state = state.copy(serverPasswordMode = true)
        compose.waitForIdle()
        compose.onNodeWithTag("sync-server-sign-in").assertExists()
    }

    @Test
    fun myServerTypedCodeScreenShowsCodeAndHttpsDefault() {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                SyncScreen(
                    state = SyncUiState(loading = false, mode = SyncSetupMode.Server),
                    fields = fields(),
                    actions = SyncScreenActions(),
                )
            }
        }
        compose.onNodeWithTag("sync-server-address").assertExists()
        compose.onNodeWithTag("sync-server-use-https").assertExists()
        compose.onNodeWithTag("sync-server-code").assertExists()
        compose.onNodeWithText("Link").assertExists()
        compose.onNodeWithText("Scan QR instead").assertExists()
        compose.onNodeWithText("Sign in with username and password").assertExists()
        assertTrue(compose.onAllNodesWithTag("sync-server-sign-in").fetchSemanticsNodes().isEmpty())
    }
}
