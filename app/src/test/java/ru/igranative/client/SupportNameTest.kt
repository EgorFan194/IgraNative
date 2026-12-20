package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class SupportNameTest {
    @Test fun readsEmptyAndExistingNames() {
        assertEquals("", parseChatName("""<textarea name="name"></textarea>"""))
        assertEquals("Дима", parseChatName("""<textarea name="name"> Дима </textarea>"""))
    }

    @Test fun rejectsMissingOrDuplicateControl() {
        assertThrows(ApiFailure::class.java) { parseChatName("<html>Login</html>") }
        assertThrows(ApiFailure::class.java) {
            parseChatName("""<textarea name="name"></textarea><textarea name="name">Other</textarea>""")
        }
    }

    @Test fun validatesNameAndSaveResult() {
        assertTrue(validChatName("Дима"))
        assertFalse(validChatName(" "))
        assertFalse(validChatName("a\nb"))
        assertFalse(validChatName("<a>"))
        assertFalse(validChatName("a".repeat(81)))
        assertEquals("0", parseXml("<rss><error>0</error></rss>", "settingssave")["error"])
    }
}
