package com.voicepad.app.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskPromptTest {
    @Test fun parsesKindsTextAndTimeWords() {
        val lines = TaskPrompt.parse("TODO: Call the dentist\nEVENT: Team lunch | Thursday at noon\n")
        assertEquals(TaskPrompt.Line("TODO", "Call the dentist", null), lines[0])
        assertEquals(TaskPrompt.Line("EVENT", "Team lunch", "Thursday at noon"), lines[1])
    }

    @Test fun forgivesWhatTheGrammarShouldPrevent() {
        val lines = TaskPrompt.parse("- todo: buy milk.\n* Reminder : Pay rent | Friday.\nsome chatter\nEVENT: ")
        assertEquals(listOf("TODO" to "buy milk", "REMINDER" to "Pay rent"), lines.map { it.kind to it.text })
        assertEquals("Friday", lines[1].whenPhrase)
    }

    @Test fun dropsThinkingTags() {
        assertEquals("Text Sam", TaskPrompt.parse("REMINDER: Text Sam | Friday</think>\n")[0].text)
        assertEquals("Friday", TaskPrompt.parse("REMINDER: Text Sam | Friday</think>\n")[0].whenPhrase)
    }

    @Test fun noneParsesToNothing() {
        assertTrue(TaskPrompt.parse(TaskPrompt.NONE).isEmpty())
    }

    @Test fun theWorkedExampleMatchesItsOwnGrammarShape() {
        val lines = TaskPrompt.parse(TaskPrompt.EXAMPLE_OUT)
        assertEquals(4, lines.size)
        // Every example line must be one the grammar allows: KIND, ": ", text, optional "| when", newline.
        val shape = Regex("(TODO|REMINDER|EVENT): [^|\\n]+(\\| [^|\\n]+)?")
        TaskPrompt.EXAMPLE_OUT.trimEnd('\n').lines().forEach { assertTrue(it, shape.matches(it)) }
    }
}
