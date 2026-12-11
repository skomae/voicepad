package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cases below are real ones from the bench and from the user's own notes: the invented
 * items are the ones that came out of crosstalk and testing chatter.
 */
class TaskConfidenceTest {

    private fun task(text: String, kind: TaskKind = TaskKind.TODO, at: Long? = null, whenPhrase: String? = null) =
        NoteTask(kind = kind, text = text, whenPhrase = whenPhrase, at = at, hasTime = at != null)

    @Test
    fun `a reminder with a time is high confidence`() {
        val note = "Remind me to get toothpaste. The meeting is on Tuesday at four and we need to bring the report."
        val items = listOf(task("Get toothpaste", TaskKind.REMINDER),
            task("Bring the report to the meeting", TaskKind.TODO, whenPhrase = "Tuesday at four"))
        val scored = TaskConfidence.score(items, note)
        assertTrue(scored.joinToString { "${it.task.text}=${it.confidence}/${it.bucket}" }, scored.all { it.bucket == TaskConfidence.Bucket.HIGH })
    }

    @Test
    fun `items invented from crosstalk score low`() {
        val note = "Speaker 1: the tiny hands under the monitor thing. I'm going crazy.\n\n" +
            "Speaker 2: Stacy's watching the stream. Oh no, we're in trouble. Live chat says hi."
        val items = listOf(task("Watch the stream"), task("Live chat"), task("Talk to Chris and Rob"),
            task("Kids' next project"))
        val scored = TaskConfidence.score(items, note, TaskConfidence.Evidence(backgroundVoices = true))
        assertTrue(scored.maxByOrNull { it.confidence }!!.bucket !in setOf(
            TaskConfidence.Bucket.HIGH, TaskConfidence.Bucket.MEDIUM))
    }

    @Test
    fun `without repeated samples nothing claims to be certain`() {
        val note = "Testing testing one two three four five six seven eight nine ten"
        val scored = TaskConfidence.score(listOf(task("Test the test")), note)
        // grounded and imperative, so lexically indistinguishable — it must not be HIGH
        assertTrue(scored.single().bucket != TaskConfidence.Bucket.HIGH)
        // once a single sample out of three produces it, it drops to the bottom bucket
        assertEquals(TaskConfidence.Bucket.LOW, TaskConfidence.bucket(scored.single().confidence, 0.33f))
    }

    @Test
    fun `support from repeated samples decides the bucket`() {
        val note = "Testing testing one two three"
        val item = task("Test the test")
        val lexical = TaskConfidence.confidence(item, note)
        // all three samples produced it -> top bucket, whatever the words look like
        assertEquals(TaskConfidence.Bucket.HIGH, TaskConfidence.bucket(lexical, 1f))
        // two of three -> middle
        assertEquals(TaskConfidence.Bucket.MEDIUM, TaskConfidence.bucket(lexical, 0.67f))
        // one of three -> bottom: the model only found it some of the time
        assertEquals(TaskConfidence.Bucket.LOW, TaskConfidence.bucket(lexical, 0.33f))
        // no samples at all: words alone cannot claim the top bucket
        assertTrue(TaskConfidence.bucket(lexical, null) != TaskConfidence.Bucket.HIGH)
    }

    @Test
    fun `an item whose words are not in the note scores below one that quotes it`() {
        val note = "Remind me to call the dentist about the filling."
        val quoted = TaskConfidence.confidence(task("Call the dentist about the filling"), note)
        val invented = TaskConfidence.confidence(task("Review the quarterly roadmap"), note)
        assertTrue(quoted > invented)
    }

    @Test
    fun `chinese notes are scored, not skipped`() {
        val note = "先把电脑换一个密码。明天记得提醒我买牛奶。"
        val scored = TaskConfidence.score(listOf(task("买牛奶", TaskKind.REMINDER, whenPhrase = "明天")), note)
        assertTrue(scored.single().confidence > 0f)
    }

    @Test
    fun `buckets partition every item exactly once`() {
        val note = "Remind me to buy milk tomorrow. Also the meeting is Tuesday at four."
        val items = (1..9).map { task("Buy milk $it") }
        val scored = TaskConfidence.score(items, note)
        val buckets = TaskBuckets.of(scored)
        assertEquals(items.size, buckets.total)
        assertTrue(buckets.high.isNotEmpty())
    }
    @Test fun `a note that asks in words lifts its items`() {
        val note = "Um, so anyway, the thing about the appointment is that it is on Tuesday at four."
        val item = task("The appointment on Tuesday at four", TaskKind.EVENT, whenPhrase = "Tuesday at four")
        val plain = TaskConfidence.confidence(item, note)
        val cued = TaskConfidence.confidence(item, note, TaskConfidence.Evidence(noteHasCue = true))
        assertTrue("plain=$plain cued=$cued", cued > plain)
    }
}
