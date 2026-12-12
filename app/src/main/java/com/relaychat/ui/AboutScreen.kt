package com.relaychat.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.relaychat.R

private const val REPOSITORY_URL = "https://github.com/atopos-labs/ChatDeck"

@Composable
internal fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    var linkError by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("About", onBack)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Glyph(GlyphShape.DECK, MaterialTheme.colorScheme.primary, 36.dp)
            SettingsSectionTitle(stringResource(R.string.app_name))
            if (version.isNotBlank()) {
                Text("Version $version", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Chat history is stored on this device. Providers receive the content needed to answer your requests.")
            for ((label, path) in listOf(
                "Privacy policy" to "/blob/main/PRIVACY.md",
                "Releases" to "/releases",
                "Report an issue" to "/issues"
            )) {
                TextButton(onClick = {
                    linkError = try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, (REPOSITORY_URL + path).toUri()))
                        false
                    } catch (_: ActivityNotFoundException) {
                        true
                    }
                }) { ActionLabel(GlyphShape.EXTERNAL, label) }
            }
            if (linkError) {
                Text(
                    "Android couldn’t open the link.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
