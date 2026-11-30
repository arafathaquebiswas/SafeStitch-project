package com.safestitch.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checklist JSON file (edit inspection points outside the app) and the "photo required" completion rule. */
class ChecklistJsonTest {
    private val sample = listOf(
        ChecklistQuestion("FIRE_EXTINGUISHER", "Condition", "Pin and seal intact", critical = true, photoRequired = true),
        ChecklistQuestion("FIRE_ALARM", "Panel", "No fault lights", critical = false, photoRequired = false, active = false),
    )

    @Test
    fun exportedFileReadsBackUnchanged() {
        val text = ChecklistJson.encode(sample)
        assertTrue(text.contains("\"format\": \"safestitch-checklist\""))
        assertEquals(sample, ChecklistJson.decode(text))
    }

    @Test
    fun handWrittenFileWithOnlyTheEssentialsIsAccepted() {
        val text = """
            { "format": "safestitch-checklist",
              "questions": [ { "type": "emergency_exit", "section": " Doors ", "question": " Exit door opens outward " } ] }
        """.trimIndent()
        val q = ChecklistJson.decode(text).single()
        assertEquals("EMERGENCY_EXIT", q.type)
        assertEquals("Doors", q.section)
        assertEquals("Exit door opens outward", q.question)
        assertEquals(false, q.critical)
        assertEquals(false, q.photoRequired)
        assertEquals(true, q.active)
    }

    @Test
    fun mistakesAreExplainedToThePersonImporting() {
        fun message(text: String) = assertThrows(IllegalArgumentException::class.java) { ChecklistJson.decode(text) }.message.orEmpty()
        assertTrue(message("not json").startsWith("This is not a SafeStitch checklist file"))
        assertTrue(message("""{"format":"other","questions":[]}""").contains("not a SafeStitch checklist"))
        assertTrue(message("""{"format":"safestitch-checklist","questions":[]}""").contains("no questions"))
        assertTrue(message("""{"format":"safestitch-checklist","questions":[{"type":"ROCKET","section":"a","question":"b"}]}""").contains("unknown equipment type"))
        assertTrue(message("""{"format":"safestitch-checklist","questions":[{"type":"BOILER","section":"","question":"b"}]}""").contains("no section"))
    }

    @Test
    fun requiredPhotoBlocksSubmitUntilTakenUnlessNotApplicable() {
        fun item(result: ItemResult, hasPhoto: Boolean) =
            ItemOutcome(result = result, critical = false, note = "", photoRequired = true, hasPhoto = hasPhoto)
        val missing = CompletionRules.problems(listOf(item(ItemResult.PASS, hasPhoto = false)), "Rina")
        assertEquals(1, missing.size)
        assertTrue(missing.single().contains("required photo"))
        assertTrue(CompletionRules.problems(listOf(item(ItemResult.PASS, hasPhoto = true)), "Rina").isEmpty())
        assertTrue(CompletionRules.problems(listOf(item(ItemResult.NOT_APPLICABLE, hasPhoto = false)), "Rina").isEmpty())
        // Questions that don't ask for a photo are unaffected.
        assertTrue(CompletionRules.problems(listOf(ItemOutcome(ItemResult.PASS, false, "", hasPhoto = false)), "Rina").isEmpty())
    }
}
