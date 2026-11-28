package me.rerere.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment

/** The essential action keeps its measured space; additional actions scroll within the remainder. */
@Composable
fun PinnedActionRow(modifier: Modifier = Modifier, actions: @Composable RowScope.()->Unit, pinned: @Composable ()->Unit) {
    Row(modifier,verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,content=actions)
        pinned()
    }
}
