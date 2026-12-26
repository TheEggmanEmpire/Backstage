package com.eggman.backstage.routines

import com.eggman.backstage.exec.Box
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.testutil.FakeExecutor
import com.eggman.backstage.testutil.Screens
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoutineRecorderTest {
    private val pkg = "com.example"
    private val field = RoutineElement("field text", "field", "EditText", "", pkg)
    private val item = RoutineElement("Contact", "row", "Button", "", pkg)

    @Test fun privateEntriesBecomePausesWithoutTheirValuesOrSnapshots() {
        val recorder = RoutineRecorder()
        recorder.begin("task")
        val samples = listOf(
            Triple("correct horse", true, false), Triple("private string", false, true),
            Triple("code: 728391", false, false), Triple("4111 1111 1111 1111", false, false),
        )
        for ((value, secretFlag, fieldFlag) in samples) {
            recorder.record("task", "type_text", JSONObject().put("text", value).put("secret", secretFlag),
                TargetKind.PHONE, field.copy(text = value, description = value), pkg, secretField = fieldFlag)
        }
        recorder.record("task", "type_text", JSONObject().put("text", JSONObject().put("secret_len", 3)),
            TargetKind.PHONE, field, pkg)
        val trace = checkNotNull(recorder.trace("task"))
        assertEquals(5, trace.steps.size)
        assertTrue(trace.steps.all { it.action is RoutineAction.UserPause })
        for ((value) in samples) assertFalse(trace.toString().contains(value))
        assertFalse(trace.toString().contains("field text"))
    }

    @Test fun boundsTraceAndKeepsLastSuccessfulTask() {
        val recorder = RoutineRecorder()
        recorder.begin("first")
        recorder.record("first", "tap", JSONObject(), TargetKind.PHONE, item, pkg)
        recorder.finish("first", true)
        recorder.begin("second")
        repeat(MAX_ROUTINE_STEPS + 1) {
            recorder.record("second", "press_key", JSONObject().put("key", "back"), TargetKind.PHONE, null, pkg)
        }
        assertNull(recorder.trace("second"))
        assertTrue(recorder.issue("second").orEmpty().contains("60"))
        recorder.finish("second", false)
        assertEquals("first", recorder.lastSuccessful?.taskId)
    }

    @Test fun mergesScrollingTowardAnElementAndPausesForCoordinateTaps() {
        val recorder = RoutineRecorder()
        recorder.begin("task")
        repeat(2) {
            recorder.record("task", "scroll", JSONObject().put("direction", "down"), TargetKind.PHONE, null, pkg)
        }
        recorder.record("task", "tap", JSONObject().put("index", 1), TargetKind.PHONE, item, pkg)
        recorder.record("task", "tap", JSONObject().put("x", 80).put("y", 120), TargetKind.PHONE, null, pkg)
        val steps = checkNotNull(recorder.trace("task")).steps
        assertEquals(RoutineAction.OpenApp(pkg), steps[0].action)
        assertEquals(RoutineAction.ScrollUntil(item, "down", 2), steps[1].action)
        assertEquals(RoutineAction.Tap(item), steps[2].action)
        assertTrue(steps[3].action is RoutineAction.UserPause)
    }

    private fun traceOf(block: (RoutineRecorder) -> Unit): List<RoutineStep> {
        val recorder = RoutineRecorder()
        recorder.begin("task")
        block(recorder)
        return checkNotNull(recorder.trace("task")) { recorder.issue("task").orEmpty() }.steps
    }

    @Test fun codesEnteredOneCharacterAtATimeAreNotStored() {
        val keypad = traceOf { r ->
            for (digit in "4071") r.record("task", "tap", JSONObject().put("index", 1), TargetKind.PHONE,
                RoutineElement("$digit", "key_$digit", "Button", "", pkg), pkg, pkg)
            r.record("task", "tap", JSONObject().put("index", 1), TargetKind.PHONE, item, pkg, pkg)
        }
        assertEquals(2, keypad.size)
        assertTrue(keypad[0].action is RoutineAction.UserPause)
        assertEquals(RoutineAction.Tap(item), keypad[1].action)
        val boxes = traceOf { r ->
            for (digit in "4071") r.record("task", "type_text", JSONObject().put("text", "$digit"), TargetKind.PHONE,
                RoutineElement("", "box$digit", "EditText", "", pkg), pkg, pkg)
        }
        assertTrue(boxes.single().action is RoutineAction.UserPause)
        val keys = traceOf { r ->
            for (key in listOf("h", "shift+u", "KEYCODE_N")) r.record("task", "press_key", JSONObject().put("key", key), TargetKind.PHONE, null, pkg, pkg)
        }
        assertTrue(keys.all { it.action is RoutineAction.UserPause })
    }

    @Test fun controlWhoseLabelIsPrivateIsNotReducedToItsSharedRowId() {
        val steps = traceOf { r ->
            r.record("task", "tap", JSONObject().put("index", 1), TargetKind.PHONE, item.copy(text = "Account 73829104"), pkg, pkg)
        }
        assertTrue(steps.single().action is RoutineAction.UserPause)
        assertFalse(steps.toString().contains("73829104"))
    }

    @Test fun waitingStoresOnlyTheElementTheNextStepNeeds() {
        val steps = traceOf { r ->
            r.record("task", "launch_app", JSONObject(), TargetKind.PHONE, null, "com.launcher", pkg)
            r.record("task", "await_screen_change", JSONObject(), TargetKind.PHONE, null, pkg, pkg)
            r.record("task", "tap", JSONObject().put("index", 1), TargetKind.PHONE, item, pkg, pkg)
            r.record("task", "await_screen_change", JSONObject(), TargetKind.PHONE, null, pkg, pkg)
        }
        assertEquals(RoutineAction.WaitFor(item), steps[1].action)
        assertEquals(RoutineAction.WaitFor(quietMs = 1_000), steps[3].action)
    }

    @Test fun rowsAreNamedByTheirFirstWordAndNeverByTheirContent() = runTest {
        fun row(vararg texts: String) = Screens.node(cls = "android.view.ViewGroup", b = Box(0, 0, 1080, 200), id = "com.example:id/row",
            clickable = true, children = texts.mapIndexed { i, t -> Screens.node(t, b = Box(0, i * 20, 300, i * 20 + 20)) })
        suspend fun selector(vararg texts: String) = FakeExecutor(capture = Screens.app(row(*texts))).screen()
            .let { RoutineElement.from(it, it.elements.first()) }
        assertEquals("Alice", selector("3", "Alice", "See you at the bank").text)
        val unnamed = selector("09:30", "17")
        val steps = traceOf { it.record("task", "tap", JSONObject().put("index", 0), TargetKind.PHONE, unnamed, pkg, pkg) }
        assertTrue(steps.single().action is RoutineAction.UserPause)
    }

    @Test fun recognisesSecretsInTextAndLinks() {
        for (secret in listOf("my password is hunter2", "PIN: ab", "sk_live_4eC39HqLyjWDarjtT1", "482 913", "4111-1111-1111-1111")) {
            assertTrue(secret, RoutinePrivacy.sensitive(secret))
        }
        for (plain in listOf("See you at 08:30", "2026-12-24", "Hello Alice", "+491701234567890".take(13))) {
            assertFalse(plain, RoutinePrivacy.sensitive(plain))
        }
        for (url in listOf("https://example.com/?refresh_token=ab", "https://example.com/reset/aB3dE5fG7hI9jK1lM3nO", "https://me:pw@example.com",
            "https://example.com/cb?code=xyz", "https://example.com/?a=1%26session_id%3Dx")) assertTrue(url, RoutinePrivacy.privateUrl(url))
        assertFalse(RoutinePrivacy.privateUrl("https://www.example.com/watch?v=dQw4w9WgXcQ&list=top-10-songs-of-all-time"))
    }

    @Test fun aRowIsNeverNamedByItsState() = runTest {
        suspend fun name(vararg texts: String): String {
            val row = Screens.node(cls = "android.view.ViewGroup", b = Box(0, 0, 1080, 200), id = "com.example:id/row", clickable = true,
                children = texts.mapIndexed { i, t -> Screens.node(text = t, b = Box(0, i * 40, 1080, i * 40 + 40)) })
            val screen = FakeExecutor(capture = Screens.app(row)).screen()
            return RoutineElement.from(screen, screen.elements.first { it.resourceId.endsWith("row") }).text
        }
        assertEquals("Alice", name("Unread", "Alice", "hi"))
        assertEquals("Alice", name("Alice", "See you"))
        assertEquals("Bob", name("Gestern", "Bob"))
        assertEquals("Bob", name("未読", "Bob"))
    }
}
