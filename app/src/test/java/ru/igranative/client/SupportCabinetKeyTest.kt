package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class SupportCabinetKeyTest {
    private val sample = "00000000-0000-4000-8000-000000000001"
    @Test fun readsExplicitAssignment() {
        assertEquals(sample, parseCabinetChatKey("""<html><script>var authkey = "$sample";</script></html>"""))
        assertEquals(sample, parseCabinetChatKey("""<script>var authkey = '$sample';</script>"""))
    }
    @Test fun ignoresNonScriptAndExternalScript() {
        assertNull(parseCabinetChatKey("""<p>var authkey = "$sample";</p>"""))
        assertNull(parseCabinetChatKey("""<script src="/other.js">var authkey = "$sample";</script>"""))
    }
    @Test fun rejectsAmbiguityAndMalformedValues() {
        assertNull(parseCabinetChatKey("""<script>var authkey = "$sample"; var authkey = "$sample";</script>"""))
        assertNull(parseCabinetChatKey("""<script>var authkey = "short";</script>"""))
    }
}
