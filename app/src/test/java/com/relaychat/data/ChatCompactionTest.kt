package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCompactionTest {
    @Test fun projectReferencesCanTriggerCompactionWithoutChangingRequestInstructions() {
        val history = ChatContextHistory(21_600L, 0)
        val project = ChatProject("Use notes", files = listOf(ProjectFile("file", "notes.txt", "z".repeat(12_000))))
        val generation = GenerationPreferences(systemPrompt = project.instructions)
        fun shouldCompact(input: GenerationPreferences) =
            shouldAutoCompact(8192, history.estimate("hello", emptyList(), input.systemPrompt).textTokens, 512)
        assertTrue(shouldCompact(generation.withProjectReferences(project)))
        assertFalse(shouldCompact(generation))
        assertEquals(generation, generation.withProjectReferences(null))
        assertEquals(generation, generation.withProjectReferences(ChatProject()))
    }

    private val history = (0..11).map { index ->
        val role = if (index % 2 == 0) Role.USER else Role.ASSISTANT
        Message("message-$index", "chat", index, role, "Original message $index")
    }
    private val prefix = history.compactionPrefix()
    private val compaction = ChatCompaction("chat", prefix.last().position, prefix.compactionFingerprint(), "Summary")

    @Test
    fun summarizesOnlyOlderTurnsAndRetainsTheRecentTranscriptVerbatim() {
        assertEquals(history.take(4), prefix)
        assertTrue(history.take(8).compactionPrefix().isEmpty())
        val active = history.validCompaction(compaction)
        assertEquals(compaction, active)
        assertEquals(history.drop(4), history.recentMessages(active).requestMessages())
        assertEquals(12, history.size)
        assertEquals(history, history.recentMessages(null))
    }

    @Test
    fun rerunningCompactionUsesOnlyNewOlderTurnsAndKeepsThePreviousSummary() {
        val later = history + history.take(2).map { it.copy(id = "later-${it.id}", position = it.position + 12) }

        assertEquals(compaction, later.validCompaction(compaction))
        assertEquals(later.subList(4, 6), later.compactionPrefix().recentMessages(compaction))
        assertEquals("Summary", compaction.summary)
    }

    @Test
    fun invalidatesStaleSummariesAfterAnOlderEditDeletionOrAttachmentChange() {
        assertNull(history.drop(1).validCompaction(compaction))
        assertNull(history.take(3).validCompaction(compaction))
        assertNull(changing(0) { it.copy(text = "Edited prompt") }.validCompaction(compaction))
        assertNull(changing(1) { it.copy(status = MessageStatus.STOPPED) }.validCompaction(compaction))
        assertNull(changing(2) { it.copy(attachmentData = "[{}]") }.validCompaction(compaction))

        val recentEdit = changing(4) { it.copy(text = "Edited recent prompt") }
        assertEquals(compaction, recentEdit.validCompaction(compaction))
        assertEquals("Edited recent prompt", recentEdit.recentMessages(compaction).first().text)
        assertEquals(compaction, changing(1) { it.copy(bookmarkedAt = 100) }.validCompaction(compaction))
    }

    @Test
    fun carriesForwardSummaryForBranchWithNewIdsAndRenumberedPositions() {
        val source = history.map { it.copy(position = it.position * 2) }.take(9)
        val sourcePrefix = source.take(prefix.size)
        val saved = compaction.copy(
            throughPosition = sourcePrefix.last().position,
            fingerprint = sourcePrefix.compactionFingerprint()
        )
        val cloned = cloneBranch(source)

        val carried = source.compactionForBranch(saved, cloned)

        assertEquals("Summary", carried?.summary)
        assertEquals("branch", carried?.conversationId)
        assertEquals(3, carried?.throughPosition)
        assertEquals(carried, cloned.validCompaction(carried))
        assertEquals(cloned.drop(4), cloned.recentMessages(carried))
    }

    @Test
    fun cannotCarrySummaryIntoAnEarlierBranchOrIncludeContentAfterThePrompt() {
        for (count in 1..prefix.size) {
            val source = history.take(count)
            assertNull(source.compactionForBranch(compaction, cloneBranch(source)))
        }
        val edited = changing(0) { it.copy(text = "Edited older message") }
        assertNull(edited.compactionForBranch(compaction, cloneBranch(edited)))
    }

    @Test
    fun branchNeverBorrowsAnEarlierPromptAfterDeletion() {
        val orphan = history.filterNot { it.position == 6 }
        assertTrue(orphan.branchMessages(history[7].id).isEmpty())
        val gap = orphan.filterNot { it.position == 5 }
        assertTrue(gap.branchMessages(history[7].id).isEmpty())
        assertTrue(gap.branchMessages("missing").isEmpty())
        assertEquals(history[8], gap.branchMessages(history[9].id).last())
        assertEquals(history[4], gap.branchMessages(history[4].id).last())
    }

    @Test
    fun branchUsesTheSelectedReplyPromptAndItsEffectiveContext() {
        val source = changing(0) {
            it.copy(attachmentData = encodeAttachments(listOf(ChatAttachment("old-image", "photo.png", "image/png", 4))))
        }
        val saved = compaction.copy(fingerprint = source.take(prefix.size).compactionFingerprint())
        val recentBranch = source.branchMessages(history[7].id)
        val earlyBranch = source.branchMessages(history[1].id)

        assertEquals(source.take(7), recentBranch)
        assertEquals(source.subList(4, 7), recentBranch.recentMessages(recentBranch.validBranchCompaction(saved)))
        assertEquals(source.take(1), earlyBranch.recentMessages(earlyBranch.validBranchCompaction(saved)))
        assertTrue(source.branchMessages("missing").isEmpty())
    }

    @Test
    fun retryRequiresTheImmediatelyPrecedingPrompt() {
        assertTrue(history.hasRetryableReply())
        assertTrue(changing(11) { it.copy(status = MessageStatus.FAILED) }.hasRetryableReply())
        assertFalse(changing(11) { it.copy(status = MessageStatus.STREAMING) }.hasRetryableReply())
        assertFalse(history.filter { it.position != 10 }.hasRetryableReply())
        assertFalse(history.filter { it.position != 9 && it.position != 10 }.hasRetryableReply())
        assertFalse(history.dropLast(1).hasRetryableReply())
    }

    @Test
    fun chunksLongTranscriptsWithoutDroppingTextOrSplittingSurrogatePairs() {
        val excerpts = listOf("abc", "🙂 more text", "\n", "final")
        val chunks = compactionChunks(excerpts.asSequence(), maxChars = 4).toList()

        assertEquals(excerpts.joinToString(""), chunks.joinToString(""))
        assertEquals("abc", chunks.first())
        assertTrue(chunks.all { it.length in 1..4 && !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })
    }

    @Test
    fun triggersAtEightyFivePercentOrWhenMoreReplySpaceIsReserved() {
        assertFalse(shouldAutoCompact(10_000, 8_499, 0))
        assertTrue(shouldAutoCompact(10_000, 8_500, 0))
        assertFalse(shouldAutoCompact(10_000, 6_999, 3_000))
        assertTrue(shouldAutoCompact(10_000, 7_000, 3_000))
        assertFalse(shouldAutoCompact(null, 100_000, 0))
    }

    @Test
    fun pendingTextEstimateCountsTrimmedPromptDocumentsAndSystemPrompt() {
        val attachments = listOf(
            ChatAttachment("note", "note.txt", "text/plain", 120),
            ChatAttachment("photo", "photo.png", "image/png", 10_000)
        )

        assertEquals(132L, pendingTextContextCharacters("  hello  ", attachments, "system!"))
        assertEquals(125L, pendingTextContextCharacters("  hello  ", attachments, null))
    }

    @Test
    fun pendingPromptCountsAsOneOfTheFourRecentTurns() {
        val savedTurns = history.take(8)

        assertTrue(savedTurns.compactionPrefix().isEmpty())
        assertEquals(savedTurns.take(2), savedTurns.compactionPrefix(COMPACTION_RECENT_TURNS - 1))
        assertTrue(savedTurns.take(6).compactionPrefix(COMPACTION_RECENT_TURNS - 1).isEmpty())
    }

    private fun changing(index: Int, change: (Message) -> Message) =
        history.mapIndexed { position, message -> if (position == index) change(message) else message }

    private fun cloneBranch(source: List<Message>): List<Message> =
        source.mapIndexed { index, message -> message.copy(id = "cloned-$index", conversationId = "branch", position = index) }
}
