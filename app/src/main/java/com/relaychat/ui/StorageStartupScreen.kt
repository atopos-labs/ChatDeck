package com.relaychat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun StorageStartupScreen(failed: Boolean, onRetry: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding().padding(20.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 360.dp).verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Glyph(GlyphShape.DECK, MaterialTheme.colorScheme.primary, 36.dp)
                Text(
                    if (failed) "Couldn’t open chat storage" else "Opening ChatDeck",
                    style = MaterialTheme.typography.titleLarge
                )
                if (failed) {
                    Text(
                        "Check that your device has free storage, then try again.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = onRetry) { ActionLabel(GlyphShape.RETRY, "Try again") }
                } else {
                    ReplyDots("Opening chat storage")
                }
            }
        }
    }
}
