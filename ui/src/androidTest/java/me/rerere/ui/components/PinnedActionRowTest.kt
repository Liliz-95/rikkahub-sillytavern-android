package me.rerere.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class PinnedActionRowTest {
    @get:Rule val compose=createComposeRule()
    @Test fun narrowDrawerKeepsSettingsVisibleAndAllOtherActionsReachable() {
        var clicks=0
        compose.setContent { MaterialTheme { PinnedActionRow(Modifier.width(240.dp).testTag("footer"),actions={
            repeat(6) { index -> TextButton(onClick={},modifier=Modifier.width(60.dp)) { Text("功能"+index) } }
        },pinned={ TextButton(onClick={clicks++},modifier=Modifier.width(60.dp)) { Text("设置") } }) } }
        compose.onNodeWithText("设置").assertIsDisplayed().performClick()
        assertEquals(1,clicks)
        val parent=compose.onNodeWithTag("footer").fetchSemanticsNode().boundsInRoot
        val settings=compose.onNodeWithText("设置").fetchSemanticsNode().boundsInRoot
        assertTrue(settings.left>=parent.left && settings.right<=parent.right)
        repeat(6) { compose.onNodeWithText("功能"+it).assertExists() }
        compose.onNodeWithText("功能5").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("设置").assertIsDisplayed().performClick()
        assertEquals(2,clicks)
    }
}
