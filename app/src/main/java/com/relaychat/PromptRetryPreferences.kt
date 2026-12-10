package com.relaychat

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.relaychat.network.MAX_PROMPT_RETRIES

internal val Context.relayPreferences by preferencesDataStore("relay_preferences")
internal val promptRetryKey = intPreferencesKey("prompt_retry_limit")

internal fun Preferences.retryLimit(): Int = (this[promptRetryKey] ?: MAX_PROMPT_RETRIES).coerceIn(0, MAX_PROMPT_RETRIES)
