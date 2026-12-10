package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentMimeTypeTest {
    @Test fun normalizesAudioTypesReportedByFileProviders() {
        assertEquals("audio/wav", attachmentMimeType("Audio/X-WAV; rate=44100", "Voice"))
        assertEquals("audio/mp4", attachmentMimeType("audio/x-m4a", "Voice"))
        assertEquals("audio/flac", attachmentMimeType("audio/x-flac", "Recording"))
    }

    @Test fun recoversKnownMediaTypesWhenTheProviderOmitsTheType() {
        assertEquals("audio/mp4", attachmentMimeType(null, "Voice.M4A"))
        assertEquals("video/quicktime", attachmentMimeType("application/octet-stream", "Clip.mov"))
        assertEquals("application/octet-stream", attachmentMimeType("application/octet-stream", "Unknown"))
    }

    @Test fun specificProviderTypeWinsOverTheExtension() {
        assertEquals("audio/mp4", attachmentMimeType("audio/mp4", "Audio.mp4"))
        assertEquals("text/plain", attachmentMimeType("text/plain", "Transcript.wav"))
    }
}
