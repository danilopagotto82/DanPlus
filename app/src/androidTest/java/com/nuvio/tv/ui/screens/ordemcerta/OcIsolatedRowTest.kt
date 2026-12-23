package com.nuvio.tv.ui.screens.ordemcerta

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nuvio.tv.core.ordemcerta.OcCardModel
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OcIsolatedRowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun syntheticReferencesKeepOccurrenceIdentityAndNoDetailTarget() {
        val cards = listOf("Obra sintetica 1", "Obra sintetica 2", "Obra sintetica 3")
            .mapIndexed { index, name -> OcCardModel("fixture:entry:$index", name, index + 1) }
        var selected: OcCardModel? = null
        compose.setContent {
            NuvioTheme {
                OcIsolatedRow("Jornada", cards, portrait = true, onSelect = { selected = it },
                    requestedFocusId = cards[1].id)
            }
        }
        compose.onNodeWithText("Jornada").assertIsDisplayed()
        compose.onNodeWithText("Obra sintetica 3", useUnmergedTree = false).performClick()
        compose.runOnIdle {
            assertEquals(cards[2].id, selected?.id)
            assertNull(selected?.navigation)
        }
    }
}
