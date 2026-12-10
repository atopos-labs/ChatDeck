package com.relaychat.data.backup

import android.net.Uri
import com.relaychat.data.ChatDatabase
import com.relaychat.data.PromptTemplate
import com.relaychat.data.SavedPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class SavedPromptBackupTest {
    @Test
    fun templateOnlyZipRestoresOnceAndKeepsEditsMadeDuringReview() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val service = ChatBackupService(context)
        val dao = ChatDatabase.get(context).chatDao()
        val template = SavedPrompt("template", "Résumé", "Summarize {{topic}} for {{audience}}.")
        val other = SavedPrompt("rewrite", "Rewrite", "Rewrite this more concisely.")
        dao.savePrompt(template)
        dao.savePrompt(other)
        val uri = Uri.fromFile(File(context.cacheDir, "templates.zip"))

        val exported = service.export(uri)
        assertEquals(0, exported.conversations)
        assertEquals(2, exported.savedPrompts)
        dao.deletePrompt(template.id)
        dao.deletePrompt(other.id)
        val review = service.prepareRestore(uri)
        try {
            assertEquals(2, review.preview.newSavedPrompts)
            val local = other.copy(text = "Keep the edit on this device.")
            dao.savePrompt(local)
            val changed = try {
                service.restore(review, review.preview)
                throw AssertionError("The changed restore preview needs fresh approval")
            } catch (change: RestorePreviewChanged) {
                change.preview
            }
            assertEquals(1, changed.conflictingSavedPrompts)
            assertEquals(listOf(local), dao.allSavedPrompts())
            val result = service.restore(review, changed)
            assertEquals(1, result.savedPromptsAdded)
            assertEquals(1, result.savedPromptsConflicted)
            assertEquals(listOf(local, template), dao.allSavedPrompts())
            val restored = PromptTemplate(dao.allSavedPrompts().single { it.id == template.id }.text)
            assertEquals("Summarize pricing for beginners.", restored.preview(mapOf("topic" to "pricing", "audience" to "beginners"), 500))
        } finally {
            review.close()
        }
        val repeated = service.prepareRestore(uri)
        try {
            assertEquals(0, repeated.preview.newSavedPrompts)
            assertEquals(1, repeated.preview.unchangedSavedPrompts)
            assertEquals(1, repeated.preview.conflictingSavedPrompts)
            assertEquals(0, service.restore(repeated, repeated.preview).savedPromptsAdded)
        } finally {
            repeated.close()
        }
    }
}
