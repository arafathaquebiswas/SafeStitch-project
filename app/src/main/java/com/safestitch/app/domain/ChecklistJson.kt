package com.safestitch.app.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** One inspection point in a checklist JSON file. [type] is a [CheckpointType] name, e.g. "FIRE_EXTINGUISHER". */
@Serializable
data class ChecklistQuestion(
    val type: String,
    val section: String,
    val question: String,
    val critical: Boolean = false,
    val photoRequired: Boolean = false,
    val active: Boolean = true,
)

@Serializable
private data class ChecklistFile(
    val format: String = ChecklistJson.FORMAT,
    val version: Int = 1,
    @SerialName("questions") val questions: List<ChecklistQuestion>,
)

/**
 * Checklist questions as a simple JSON file, so inspection points can be edited outside the app and loaded
 * back (Admin tools › Checklist questions › Import). Example:
 * ```
 * { "format": "safestitch-checklist", "version": 1,
 *   "questions": [ { "type": "FIRE_EXTINGUISHER", "section": "Condition", "question": "Pin and seal intact",
 *                    "critical": true, "photoRequired": true, "active": true } ] }
 * ```
 */
object ChecklistJson {
    const val FORMAT = "safestitch-checklist"
    const val MAX_SECTION = 60
    const val MAX_QUESTION = 300

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(questions: List<ChecklistQuestion>): String = json.encodeToString(ChecklistFile.serializer(), ChecklistFile(questions = questions))

    /**
     * Reads and checks a checklist file. Equipment types may be written in any case ("fire_alarm").
     * Throws [IllegalArgumentException] with a message for the person importing it.
     */
    fun decode(text: String): List<ChecklistQuestion> {
        val file = try {
            json.decodeFromString(ChecklistFile.serializer(), text)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("This is not a SafeStitch checklist file: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("This is not a SafeStitch checklist file: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
        }
        require(file.format == FORMAT) { "This file is not a SafeStitch checklist (format \"${file.format}\")." }
        require(file.questions.isNotEmpty()) { "The file has no questions." }
        val validTypes = CheckpointType.entries.joinToString { it.name }
        return file.questions.mapIndexed { index, q ->
            val n = index + 1
            val type = CheckpointType.entries.firstOrNull { it.name.equals(q.type.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("Question $n: unknown equipment type \"${q.type}\". Use one of: $validTypes.")
            require(q.section.isNotBlank()) { "Question $n has no section." }
            require(q.question.isNotBlank()) { "Question $n has no question text." }
            require(q.section.trim().length <= MAX_SECTION) { "Question $n: the section is longer than $MAX_SECTION characters." }
            require(q.question.trim().length <= MAX_QUESTION) { "Question $n: the question is longer than $MAX_QUESTION characters." }
            q.copy(type = type.name, section = q.section.trim(), question = q.question.trim())
        }
    }
}
