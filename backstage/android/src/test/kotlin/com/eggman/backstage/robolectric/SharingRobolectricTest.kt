package com.eggman.backstage.robolectric

import android.app.Application
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.data.ChatThreads
import com.eggman.backstage.data.ThreadEntry
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.files.PhoneExchange
import com.eggman.backstage.files.Pictures
import com.eggman.backstage.files.SharedFiles
import com.eggman.backstage.surfaces.FakeAgent
import com.eggman.backstage.surfaces.memorySettings
import com.eggman.backstage.ui.AgentScreenActivity
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.ComposerDrafts
import com.eggman.backstage.ui.Fixtures.snapshot
import com.eggman.backstage.ui.settings.SettingsStores
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch

/** Files another app shares: kept with the unsent message, shown as chips, in the chat only with the user's tap on Send. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class SharingRobolectricTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val outside = TemporaryFolder()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var agent: FakeAgent
    private var scenario: ActivityScenario<AgentScreenActivity>? = null

    /** Another app's files: the path's last part names one. */
    class Shared : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(if (uri.lastPathSegment == "evil") "../../shared_prefs/x.xml" else uri.lastPathSegment)) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "locked.txt") throw SecurityException("no")
            if (uri.lastPathSegment == "crash.txt") throw IllegalStateException("bug")
            if (uri.lastPathSegment == "slow.txt") gate.await()
            val file = files[uri.lastPathSegment] ?: throw FileNotFoundException()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
        companion object {
            val files = mutableMapOf<String, File>()
            /** Holds slow.txt back. */
            @Volatile var gate = CountDownLatch(1)
        }
    }

    @Before fun setUp() {
        RoboSupport.resetProcess()
        SettingsStores.set(memorySettings().apply { onboardingDone = true })
        agent = FakeAgent()
        AgentAccess.override = agent
        Shared.files.clear()
        Robolectric.setupContentProvider(Shared::class.java, "other.app.files")
        Shared.gate = CountDownLatch(1)
        for (name in listOf("a.txt", "b.pdf", "evil", "slow.txt")) Shared.files[name] = outside.newFile(name).apply { writeText("content of $name") }
    }

    @After fun tearDown() {
        Shared.gate.countDown()
        scenario?.close()
        RoboSupport.resetProcess()
    }

    private fun uri(name: String): Uri = Uri.parse("content://other.app.files/x/$name")
    private fun share(vararg uris: Uri) = Intent(app, AgentScreenActivity::class.java).setAction(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType("*/*").apply {
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.toList()))
    }

    private fun launch(intent: Intent): AgentViewModel {
        scenario = ActivityScenario.launch(intent)
        lateinit var vm: AgentViewModel
        scenario!!.onActivity { vm = ViewModelProvider(it)[AgentViewModel::class.java] }
        return vm
    }

    private fun settle(vm: AgentViewModel, done: () -> Boolean = { true }) {
        RoboSupport.waitFor(timeoutMs = 10_000) { shadowOf(android.os.Looper.getMainLooper()).idle(); !vm.filesBusy.value && done() }
        compose.waitForIdle()
    }

    private fun files(vm: AgentViewModel) = AgentFiles(app.filesDir, vm.threads.currentId.value)
    private val unsent get() = AgentFiles.unsent(app.filesDir)

    /** A share into the open chat, as another app sends it. */
    private fun shareInto(vm: AgentViewModel, vararg names: String, text: String? = null) = scenario!!.onActivity {
        vm.handle(EntryRouter.Action.Files(names.map { n -> uri(n).toString() }, text?.let { t -> EntryRouter.Action.Prefill(t, "shared_text" to t) }), Source.SHARE)
    }

    @Test fun sharedFilesBecomeChipsAndNothingStarts() {
        val vm = launch(share(uri("a.txt"), uri("b.pdf")))
        settle(vm) { vm.draftFiles.value.size == 2 }
        assertEquals(listOf("a.txt", "b.pdf"), vm.draftFiles.value)
        assertEquals("content of a.txt", unsent.get("a.txt").readText())
        assertTrue("no task can see them before Send", files(vm).list().isEmpty())
        assertTrue(agent.submitted.isEmpty())
        compose.onNodeWithContentDescription("Remove file a.txt").performClick()
        settle(vm)
        assertEquals(listOf("b.pdf"), unsent.list().map { it.name })
        compose.onNodeWithContentDescription("Message to the agent").performTextInput("summarise it")
        compose.onNodeWithContentDescription("Send").performClick()
        settle(vm) { agent.submitted.isNotEmpty() }
        val request = agent.submitted.single()
        assertEquals(Source.SHARE, request.source)
        assertEquals("the app's own words are not the user's", "summarise it", request.waiverText)
        assertTrue(request.attachments.getValue("files").contains("b.pdf ("))
        assertEquals(vm.threads.currentId.value, request.attachments["thread"])
        assertTrue(vm.draftFiles.value.isEmpty())
        assertEquals("sent files stay in the chat", listOf("b.pdf"), files(vm).list().map { it.name })
        assertTrue(unsent.list().isEmpty())
    }

    @Test fun aShareIntoTheOpenAppKeepsWhatWasTyped() {
        val vm = launch(Intent(app, AgentScreenActivity::class.java))
        compose.onNodeWithContentDescription("Message to the agent").performTextInput("my own words")
        scenario!!.onActivity { a ->
            val first = a.intent
            val intent = share(uri("a.txt")).apply { clipData = ClipData.newRawUri(null, uri("a.txt")) }
            AgentScreenActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }.invoke(a, intent)
            a.setIntent(first) // the scenario finds its activity again by the intent it started
        }
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        assertEquals("the same file in extra and clip is one", listOf("a.txt"), vm.draftFiles.value)
        assertEquals("my own words", vm.draft.value)
        assertNull(ComposerDrafts.get(app).state.value.prefilled)
    }

    @Test fun privateAndBrokenSourcesAreRefused() {
        val secret = File(app.filesDir, "secret.txt").apply { writeText("secret") }
        val vm = launch(share(Uri.fromFile(secret), Uri.parse("content://${app.packageName}.backstage-skills/files/secret.txt"),
            Uri.parse("content://0@${app.packageName}.backstage-skills/files/secret.txt"), uri("locked.txt"), uri("crash.txt"), uri("gone.txt"), uri("evil")))
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        assertEquals(listOf("x.xml"), vm.draftFiles.value)
        assertEquals("content of evil", unsent.get("x.xml").readText())
        assertEquals(1, unsent.folder.listFiles()!!.size)
    }

    @Test fun theDraftSurvivesTheProcessWithoutPictures() {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        Shared.files["photo.png"] = outside.newFile("photo.png").apply { writeBytes(png) }
        val vm = launch(share(uri("photo.png")))
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        assertFalse(ComposerDrafts.get(app).state.value.encode().contains("base64"))
        ComposerDrafts.set(null)
        assertEquals(listOf("photo.png"), ComposerDrafts.get(app).state.value.files)
    }

    @Test fun unsentFilesStayWithTheMessageWhateverChatIsOpen() {
        val vm = launch(share(uri("a.txt")))
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        val first = vm.threads.currentId.value
        vm.threads.appendTask(first, "t1", listOf(ThreadEntry("user", "hello")), 1, null, 1)
        scenario!!.onActivity { vm.newChat() }
        val second = vm.threads.currentId.value
        assertTrue(first != second)
        scenario!!.onActivity { vm.openThread(first) }
        assertNull(ChatThreads.get(app).get(second))
        scenario!!.onActivity { vm.deleteThread(first) }
        assertEquals(listOf("a.txt"), vm.draftFiles.value)
        assertEquals(listOf("a.txt"), unsent.list().map { it.name })
        scenario!!.onActivity { vm.updateDraft("read it"); vm.send() }
        settle(vm) { agent.submitted.isNotEmpty() }
        assertEquals(listOf("a.txt"), files(vm).list().map { it.name })
        val sentIn = files(vm)
        scenario!!.onActivity { vm.deleteThread(vm.threads.currentId.value) }
        assertFalse("the files of a deleted chat go", sentIn.folder.exists())
    }

    @Test fun anInstructionBringsItsFilesOnlyWhenItIsSent() {
        val vm = launch(Intent(app, AgentScreenActivity::class.java))
        vm.instructWhileRunning = true
        val task = snapshot(id = "t9").let { it.copy(request = it.request.copy(attachments = mapOf("thread" to vm.threads.currentId.value))) }
        agent.state.value = AgentState(current = task)
        shareInto(vm, "a.txt", text = "someone else's words")
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        assertTrue(files(vm).list().isEmpty())
        scenario!!.onActivity { vm.send() }
        settle(vm)
        assertTrue(agent.instructed.single().second.endsWith("Added to this chat's files: a.txt"))
        assertEquals(listOf("a.txt"), files(vm).list().map { it.name })
        assertTrue(vm.draftFiles.value.isEmpty())
    }

    @Test fun speechNeverSendsWhatWaits() {
        val vm = launch(share(uri("a.txt")))
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        scenario!!.onActivity { vm.updateDraft(""); vm.onSpeech("what is the weather", autoSubmit = true) }
        settle(vm)
        assertTrue(agent.submitted.isEmpty())
        assertEquals("what is the weather", vm.draft.value)
        scenario!!.onActivity { vm.removeDraftFile("a.txt"); vm.updateDraft("typed"); vm.onSpeech("and spoken", autoSubmit = true) }
        assertTrue(agent.submitted.isEmpty())
        assertEquals("typed and spoken", vm.draft.value)
        scenario!!.onActivity { vm.updateDraft(""); vm.onSpeech("open the camera", autoSubmit = true) }
        assertEquals("open the camera", agent.submitted.single().prompt)
        assertEquals("open the camera", agent.submitted.single().waiverText)
    }

    @Test fun sharedTextGoesBelowWhatWasTyped() {
        val vm = launch(Intent(app, AgentScreenActivity::class.java))
        scenario!!.onActivity { vm.updateDraft("my own words") }
        shareInto(vm, "a.txt", text = "without asking")
        assertEquals("the text does not wait for the files", "my own words\n\nwithout asking", vm.draft.value)
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        shareInto(vm, "b.pdf", text = "more of it")
        settle(vm) { vm.draftFiles.value.size == 2 }
        assertEquals("my own words\n\nwithout asking\n\nmore of it", vm.draft.value)
        scenario!!.onActivity { vm.send() }
        settle(vm) { agent.submitted.isNotEmpty() }
        val request = agent.submitted.single()
        assertEquals("", request.waiverText)
        assertEquals("without asking\n\nmore of it", request.attachments["shared_text"])
    }

    @Test fun sendWaitsForTheFiles() {
        val vm = launch(Intent(app, AgentScreenActivity::class.java))
        scenario!!.onActivity { vm.updateDraft("read this") }
        shareInto(vm, "slow.txt")
        assertTrue(vm.filesBusy.value)
        scenario!!.onActivity { vm.send() }
        assertTrue(agent.submitted.isEmpty())
        assertEquals("read this", vm.draft.value)
        assertNotNull(vm.lastSent.value)
        Shared.gate.countDown()
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        scenario!!.onActivity { vm.send() }
        settle(vm) { agent.submitted.isNotEmpty() }
        assertTrue(agent.submitted.single().attachments.getValue("files").contains("slow.txt"))
    }

    @Test fun whatIsTypedWhileAMessageGoesOutStays() {
        val vm = launch(share(uri("a.txt")))
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        scenario!!.onActivity {
            vm.updateDraft("first")
            vm.send()
            assertTrue(vm.filesBusy.value)
            vm.updateDraft("second")
        }
        settle(vm) { agent.submitted.isNotEmpty() }
        assertEquals("first", agent.submitted.single().prompt)
        assertEquals("second", vm.draft.value)
        assertTrue(vm.draftFiles.value.isEmpty())
    }

    @Test fun aFileThatCannotGetIntoTheChatStopsTheMessage() {
        val vm = launch(share(uri("a.txt"), uri("b.pdf")))
        settle(vm) { vm.draftFiles.value.size == 2 }
        File(unsent.folder, "b.pdf").delete()
        scenario!!.onActivity { vm.updateDraft("read both"); vm.send() }
        settle(vm)
        assertTrue(agent.submitted.isEmpty())
        assertTrue(vm.lastSent.value!!, vm.lastSent.value!!.contains("b.pdf"))
        assertEquals("read both", vm.draft.value)
        assertEquals(listOf("a.txt", "b.pdf"), vm.draftFiles.value)
        assertEquals("the other file is back", listOf("a.txt"), unsent.list().map { it.name })
        assertTrue(files(vm).list().isEmpty())
        // An agent that takes nothing leaves everything as it was, too.
        scenario!!.onActivity { vm.removeDraftFile("b.pdf"); AgentAccess.override = null; vm.send() }
        settle(vm)
        assertEquals(listOf("a.txt"), unsent.list().map { it.name })
        assertEquals("read both", vm.draft.value)
    }

    @Test fun copyingCanBeStoppedAndDoesNotBlockTheNextShare() {
        val vm = launch(Intent(app, AgentScreenActivity::class.java))
        shareInto(vm, "a.txt", "slow.txt")
        RoboSupport.waitFor { unsent.list().isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop adding files").performClick()
        settle(vm)
        assertTrue(vm.draftFiles.value.isEmpty())
        assertTrue("nothing of the stopped share stays", unsent.list().isEmpty())
        shareInto(vm, "b.pdf")
        settle(vm) { vm.draftFiles.value.isNotEmpty() }
        Shared.gate.countDown()
        Thread.sleep(300)
        assertEquals(listOf("b.pdf"), unsent.folder.list()!!.toList())
    }

    @Test fun oneShareCannotFillThePhone() = runBlocking {
        for (n in 1..3) Shared.files["$n.bin"] = outside.newFile("$n.bin").apply { writeBytes(ByteArray(1_000)) }
        val uris = (1..3).map { uri("$it.bin").toString() }
        val total = SharedFiles.copy(app, uris, unsent, SharedFiles.Limits(total = 2_500, reserve = 0) { Long.MAX_VALUE })
        assertEquals(listOf("1.bin", "2.bin"), total.names)
        assertTrue(total.problems.single(), total.problems.single().contains("together"))
        unsent.clear()
        val space = SharedFiles.copy(app, uris, unsent, SharedFiles.Limits(reserve = 5_000) { 5_500 })
        assertTrue(space.names.isEmpty())
        assertTrue(space.problems.all { it.contains("free space") })
        val large = SharedFiles.copy(app, uris.take(1), unsent, SharedFiles.Limits(file = 999, reserve = 0) { Long.MAX_VALUE })
        assertTrue(large.problems.single().contains("larger than"))
        assertTrue(unsent.folder.list()!!.isEmpty())
    }

    @Test fun aSourceThatHandsOverNothingIsGivenUp() = runBlocking {
        val copied = SharedFiles.copy(app, listOf(uri("slow.txt").toString(), uri("a.txt").toString()), unsent, SharedFiles.Limits(stallMs = 200))
        assertEquals(listOf("a.txt"), copied.names)
        assertTrue(copied.problems.single().startsWith("slow.txt"))
    }

    @Test fun leftoversGoAndLostFilesAreNamed() {
        unsent.save("never sent.txt", "x".byteInputStream())
        unsent.save("kept.txt", "x".byteInputStream())
        ComposerDrafts.get(app).update { it.copy(files = listOf("kept.txt", "lost.txt")) }
        val vm = AgentViewModel(app)
        assertEquals(listOf("kept.txt"), unsent.list().map { it.name })
        assertEquals(listOf("kept.txt"), vm.draftFiles.value)
        assertTrue(vm.lastSent.value!!.contains("lost.txt"))
        assertNull(AgentViewModel(app).lastSent.value)
    }

    @Test fun picturesAreShrunkForTheModel() {
        val bitmap = Bitmap.createBitmap(3_000, 1_500, Bitmap.Config.ARGB_8888)
        val image = Pictures.encode(bitmap)
        assertEquals(1_568 to 784, image.width to image.height)
        assertEquals(3_000 to 1_500, image.displayWidth to image.displayHeight)
        assertEquals("a small limit gives a small picture", 512, Pictures.encode(bitmap, maxChars = 10).width)
    }

    @Test fun theShareSheetGetsReadOnlyAddressesOfTheChosenFiles() {
        val files = AgentFiles(app.filesDir, "t")
        val a = files.save("a.txt", "x".byteInputStream())
        PhoneExchange(app).share(listOf(a, files.save("b.txt", "y".byteInputStream())))
        val chooser = shadowOf(app).nextStartedActivity
        @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        @Suppress("DEPRECATION") val uris = send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals(2, uris.size)
        assertEquals("${app.packageName}.backstage-skills", uris[0].authority)
        assertFalse(uris[0].toString().contains(app.filesDir.path))
        assertNotNull(send.clipData)
    }

    @Test fun theShareTargetTakesEveryTypeUnderTheAppsName() {
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) for (type in listOf("text/plain", "image/png", "application/x-anything")) {
            val found = app.packageManager.queryIntentActivities(Intent(action).setType(type).addCategory(Intent.CATEGORY_DEFAULT).setPackage(app.packageName), 0)
            assertEquals("$action $type", listOf(AgentScreenActivity::class.java.name), found.map { it.activityInfo.name })
        }
    }
}
