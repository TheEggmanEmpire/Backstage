package com.eggman.backstage.routines

import com.eggman.backstage.exec.TargetKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoutineValuesTest {
    private val pkg = "com.example"
    private val element = RoutineElement("Alice", "row", "Button", "", pkg)
    private val id = "935cbf93-fb7d-4202-9ba7-d7cae2a6e136"
    private val steps = listOf(
        RoutineStep(pkg, RoutineAction.Tap(element)),
        RoutineStep(pkg, RoutineAction.Type(element.copy(text = ""), "Hello Alice")),
        RoutineStep(pkg, RoutineAction.OpenUrl("https://example.com/Alice?person=Alice&mode=view#Alice")),
    )

    @Test fun fillsOnlyTextAndQueryValuesUnlessTheBlankSelectsAnItem() {
        val blanks = listOf(RoutineBlank("contact", "Alice"))
        val templated = RoutineValues.template(steps, blanks)
        val routine = Routine(id, "Morning", TargetKind.PHONE, templated, blanks, "CHAT")
        val filled = RoutineValues.fill(routine, mapOf("contact" to "山田 & M+M/#"))
        assertEquals(RoutineAction.Tap(element), filled[0].action)
        assertEquals("Hello 山田 & M+M/#", (filled[1].action as RoutineAction.Type).text)
        assertEquals("https://example.com/Alice?person=%E5%B1%B1%E7%94%B0%20%26%20M%2BM%2F%23&mode=view#Alice",
            (filled[2].action as RoutineAction.OpenUrl).url)
        val itemBlanks = blanks.map { it.copy(selectsItem = true) }
        val withItem = routine.copy(steps = RoutineValues.template(steps, itemBlanks), blanks = itemBlanks)
        assertEquals("Bob", (RoutineValues.fill(withItem, mapOf("contact" to "Bob"))[0].action as RoutineAction.Tap).element.text)
    }

    @Test fun changingSelectorOptInLeavesTypeTemplatesIntact() {
        val originals = listOf(RoutineBlank("contact", "Alice"))
        val routine = Routine(id, "Morning", TargetKind.PHONE, RoutineValues.template(steps, originals), originals, "CHAT")
        val enable = listOf(RoutineBlank("contact", "Bob", selectsItem = true))
        val enabled = routine.copy(steps = RoutineValues.editSelectors(routine, enable), blanks = enable)
        val withCarol = RoutineValues.fill(enabled, mapOf("contact" to "Carol"))
        assertEquals("Carol", (withCarol[0].action as RoutineAction.Tap).element.text)
        assertEquals("Hello Carol", (withCarol[1].action as RoutineAction.Type).text)
        val disable = listOf(RoutineBlank("contact", "Bob"))
        val disabled = enabled.copy(steps = RoutineValues.editSelectors(enabled, disable), blanks = disable)
        assertEquals("Bob", (RoutineValues.fill(disabled, mapOf("contact" to "Carol"))[0].action as RoutineAction.Tap).element.text)
    }

    @Test fun refusesBlankInAuthorityAndDoesNotExpandUserInputTwice() {
        val blanks = listOf(RoutineBlank("contact", "Alice"))
        val invalid = Routine(id, "Morning", TargetKind.PHONE,
            listOf(RoutineStep(pkg, RoutineAction.OpenUrl("https://{contact}/path"))), blanks, "CHAT")
        assertThrows(IllegalArgumentException::class.java) { RoutineValues.fill(invalid, emptyMap()) }
        val valid = invalid.copy(steps = RoutineValues.template(steps, blanks))
        assertEquals("Hello {contact}", (RoutineValues.fill(valid, mapOf("contact" to "{contact}"))[1].action as RoutineAction.Type).text)
        assertThrows(IllegalArgumentException::class.java) { RoutineValues.fill(valid, mapOf("contact" to "892643")) }
    }

    @Test fun privateBlanksAreRefusedAndExamplesDoNotMatchInsideWords() {
        for (name in listOf("password", "otp", "pin", "card_number")) {
            assertThrows(IllegalArgumentException::class.java) { RoutineValues.template(steps, listOf(RoutineBlank(name, "Alice"))) }
        }
        assertThrows(IllegalArgumentException::class.java) { RoutineValues.template(steps, listOf(RoutineBlank("part", "Al"))) }
        val routine = Routine(id, "Morning", TargetKind.PHONE, steps, listOf(RoutineBlank("code_word", "728391")), "CHAT")
        assertThrows(IllegalArgumentException::class.java) { RoutineCodec.encode(listOf(routine)) }
    }

    @Test fun codecSkipsCorruptRoutinesAndKeepsLaterEntries() {
        val routine = Routine(id, "Morning", TargetKind.PHONE, steps, createdBy = "CHAT")
        val encoded = RoutineCodec.encode(listOf(routine))
        val parsed = JSONObject(encoded)
        val entry = parsed.getJSONArray("routines").getJSONObject(0)
        val corrupt = JSONObject(entry.toString())
        corrupt.getJSONArray("steps").getJSONObject(1).put("text", "4111 1111 1111 1111")
        parsed.put("routines", JSONArray().put("bad").put(corrupt).put(entry))
        assertEquals(listOf(routine), RoutineCodec.decode(parsed.toString()))
        assertTrue(RoutineCodec.decode("{broken").isEmpty())
        assertTrue(RoutineCodec.decode(parsed.put("version", 9).toString()).isEmpty())
    }

    @Test fun aBackupKeepsRoutinesAndDropsInvalidOnes() {
        val tap = RoutineAction.Tap(RoutineElement("Next", "", "Button", "", "com.example"))
        val routine = Routine("935cbf93-fb7d-4202-9ba7-d7cae2a6e136", "Morning", TargetKind.PHONE, listOf(RoutineStep("com.example", tap)), createdBy = "CHAT")
        val stored = org.json.JSONObject(RoutineCodec.encode(listOf(routine)))
        stored.getJSONArray("routines").put(org.json.JSONObject().put("id", "../../x"))
        assertEquals(listOf(routine), RoutineCodec.decode(RoutineCodec.portable(stored.toString())))
        assertTrue(RoutineCodec.PREFS in com.eggman.backstage.data.SettingsBackup.preferenceFiles)
        assertTrue(com.eggman.backstage.data.SettingsBackup.includeKey(RoutineCodec.PREFS, RoutineCodec.KEY))
    }
}
