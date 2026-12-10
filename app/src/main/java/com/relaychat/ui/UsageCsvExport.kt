package com.relaychat.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.relaychat.data.RequestActivity
import com.relaychat.data.UsageWindow
import com.relaychat.data.writeUsageCsv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId

internal class UsageCsvExport : ViewModel() {
    private var pending: Selection? = null
    var exporting by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun choose(entries: List<RequestActivity>, window: UsageWindow, zone: ZoneId, launch: (String) -> Unit) {
        if (exporting || entries.isEmpty()) return
        pending = Selection(entries, zone)
        message = null
        exporting = true
        val dates = if (window.start == window.end) window.start.toString() else "${window.start}_to_${window.end}"
        try {
            launch("chatdeck-usage-$dates.csv")
        } catch (_: android.content.ActivityNotFoundException) {
            pending = null
            exporting = false
            message = "No file picker is available."
        }
    }

    fun save(uri: Uri?, resolver: ContentResolver) {
        val selection = pending
        pending = null
        if (uri == null || selection == null) {
            exporting = false
            if (uri != null) message = "Export interrupted. Select Export CSV again."
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open export file")
                    stream.bufferedWriter().use { writeUsageCsv(selection.entries, selection.zone, it) }
                }
                val count = selection.entries.size
                message = "Exported ${compactNumber(count)} ${if (count == 1) "request" else "requests"} to CSV."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Could not save the CSV. Try a different location."
            } finally {
                exporting = false
            }
        }
    }

    private data class Selection(val entries: List<RequestActivity>, val zone: ZoneId)
}
