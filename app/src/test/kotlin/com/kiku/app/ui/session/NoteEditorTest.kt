package com.kiku.app.ui.session

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteEditorTest {
    @Test
    fun numberedListReplacesPrefixesOnSelectedLinesOnlyAndKeepsSelectionDirection() {
        val source = "start\n  - first\n## second\nthird"
        val note = TextFieldValue(source, TextRange(source.indexOf("third"), source.indexOf("first")))
        val numbered = note.toggleNoteMarker("1. ")
        val expected = "start\n  1. first\n2. second\nthird"
        assertEquals(expected, numbered.text)
        assertEquals(TextRange(expected.indexOf("third"), expected.indexOf("first")), numbered.selection)
        assertEquals("start\n  first\nsecond\nthird", numbered.toggleNoteMarker("1. ").text)
    }

    @Test
    fun checkAndUncheckTasksKeepTheTextAndExistingCompletions() {
        val source = "- [x] Sent\nTo send"
        val note = TextFieldValue(source, TextRange(6, source.length))
        val tasks = note.toggleNoteMarker("- [ ] ")
        assertEquals("- [x] Sent\n- [ ] To send", tasks.text)
        val checked = tasks.toggleNoteMarker("- [x] ")
        assertEquals("- [x] Sent\n- [x] To send", checked.text)
        assertEquals("- [ ] Sent\n- [ ] To send", checked.toggleNoteMarker("- [x] ").text)
        assertEquals("Sent\nTo send", tasks.toggleNoteMarker("- [ ] ").text)
    }

    @Test
    fun multilineBoldSkipsBlockPrefixesWhitespaceAndEmptyParagraphsAndTogglesOff() {
        val source = "## Memo \n\n- item\n> quote"
        val note = TextFieldValue(source, TextRange(source.length, 0))
        val bold = note.toggleNoteStyle(NoteFormat.BOLD)
        assertEquals("## **Memo** \n\n- **item**\n> **quote**", bold.text)
        assertEquals(TextRange(bold.text.length - 2, 0), bold.selection)
        assertEquals(note, bold.toggleNoteStyle(NoteFormat.BOLD))
    }

    @Test
    fun selectedWordsAndNestedStylesCanBeToggledIndependently() {
        val plain = TextFieldValue("A ship date", TextRange(2, 6))
        val bold = plain.toggleNoteStyle(NoteFormat.BOLD)
        assertEquals(TextFieldValue("A **ship** date", TextRange(4, 8)), bold)
        val italic = bold.toggleNoteStyle(NoteFormat.ITALIC)
        assertEquals(TextRange(5, 9), italic.selection)
        assertEquals(bold, italic.toggleNoteStyle(NoteFormat.ITALIC))
        assertEquals(plain, bold.toggleNoteStyle(NoteFormat.BOLD))
        val marked = bold.copy(selection = TextRange(2, 10))
        assertEquals(plain, marked.toggleNoteStyle(NoteFormat.BOLD))
    }

    @Test
    fun removingOuterBoldKeepsInnerEmphasisAndTheOriginalSelection() {
        val italic = TextFieldValue("*word*", TextRange(1, 5))
        val both = italic.toggleNoteStyle(NoteFormat.BOLD)
        assertEquals(italic, both.toggleNoteStyle(NoteFormat.BOLD))
        val nested = TextFieldValue("**_word_**", TextRange(3, 7))
        assertEquals(TextFieldValue("_word_", TextRange(1, 5)), nested.toggleNoteStyle(NoteFormat.BOLD))
    }

    @Test
    fun partialSelectionCanRemoveOrExtendAnExistingStyle() {
        val note = TextFieldValue("**new ship date**", TextRange(6, 10))
        val split = note.toggleNoteStyle(NoteFormat.BOLD)
        assertEquals("**new** ship **date**", split.text)
        assertEquals(TextRange(8, 12), split.selection)
        val mixed = TextFieldValue("**new** ship", TextRange(2, 12))
        assertEquals("**new ship**", mixed.toggleNoteStyle(NoteFormat.BOLD).text)
    }

    @Test
    fun aCollapsedStyleAppliesToTypingAndCanBeStoppedWithoutSavingEmptyDelimiters() {
        val writes = mutableListOf<String>()
        val editor = NoteEditor("A ") { writes += it }
        editor.format(NoteFormat.BOLD)
        assertTrue(writes.isEmpty())
        assertTrue(editor.active(NoteFormat.BOLD))
        editor.input(TextFieldValue("A word", TextRange(6)))
        assertEquals(TextFieldValue("A **word**", TextRange(8)), editor.value)
        editor.format(NoteFormat.BOLD)
        assertFalse(editor.active(NoteFormat.BOLD))
        assertEquals(TextRange(10), editor.value.selection)
        editor.input(TextFieldValue("A **word** more", TextRange(15)))
        assertEquals(listOf("A **word**", "A **word** more"), writes)
    }

    @Test
    fun selectionChangesDoNotWriteOrConsumeHistoryAndANewEditInvalidatesRedo() {
        val writes = mutableListOf<String>()
        val editor = NoteEditor("one") { writes += it }
        val selection = TextFieldValue("one", TextRange(0, 3))
        editor.input(selection)
        assertFalse(editor.canUndo)
        editor.format(NoteFormat.ITALIC)
        val italic = editor.value
        editor.format(NoteFormat.QUOTE)
        assertEquals("> ${italic.text}", editor.value.text)
        editor.undo()
        assertEquals(italic, editor.value)
        editor.undo()
        assertEquals(selection, editor.value)
        editor.redo()
        assertEquals(italic, editor.value)
        assertTrue(editor.canRedo)
        editor.format(NoteFormat.HEADING_1)
        assertFalse(editor.canRedo)
        assertEquals(listOf(italic.text, "> ${italic.text}", italic.text, "one", italic.text, "# ${italic.text}"),
            writes)
    }

    @Test
    fun deletingTheLastVisibleWordOrAListPrefixDoesNotStrandHiddenSyntax() {
        val item = NoteEditor("- [ ] item", TextRange(6)) {}
        item.input(TextFieldValue("- [ ]item", TextRange(5)))
        assertEquals(TextFieldValue("item", TextRange(0)), item.value)
        val bold = NoteEditor("A **word**!", TextRange(4, 8)) {}
        bold.input(TextFieldValue("A ****!", TextRange(4)))
        assertEquals(TextFieldValue("A !", TextRange(2)), bold.value)
        val end = NoteEditor("A **cat**") {}
        end.input(TextFieldValue("A **cat*", TextRange(8)))
        assertEquals(TextFieldValue("A **ca**", TextRange(6)), end.value)
    }

    @Test
    fun whitespaceAfterStyledTextDoesNotExposeMarkdownOrBreakListContinuation() {
        val word = NoteEditor("**word**", TextRange(6)) {}
        word.input(TextFieldValue("**word **", TextRange(7)))
        assertEquals(TextFieldValue("**word** ", TextRange(9)), word.value)
        val line = NoteEditor("- **task**", TextRange(8)) {}
        line.input(TextFieldValue("- **task\n**", TextRange(9)))
        assertEquals(TextFieldValue("- **task**\n- ", TextRange(13)), line.value)
    }

    @Test
    fun enterContinuesListsResetsCompletionAndExitsOnAnEmptyItem() {
        fun enter(text: String): String {
            val editor = NoteEditor(text) {}
            editor.input(TextFieldValue("$text\n", TextRange(text.length + 1)))
            return editor.value.text
        }
        assertEquals("9. one\n10. ", enter("9. one"))
        assertEquals("  - [x] done\n  - [ ] ", enter("  - [x] done"))
        assertEquals("- one\n", enter("- one\n- "))
        assertEquals("# title\n", enter("# title"))
    }
}
