package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.data.TaskRecordCodec
import com.eggman.backstage.llm.Part
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.script
import com.eggman.backstage.testutil.ScriptedLlm.Companion.text
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pictures that go with a message reach the model as pictures, never as text. */
class PictureAttachmentTest {
    private val attachments = mapOf("files" to "a.jpg (image/jpeg, 3 bytes)", "picture a.jpg" to "data:image/jpeg;base64,QUJD", "picture b.jpg" to "data:image/jpeg;base64,***")

    private fun firstMessage(vision: Boolean): com.eggman.backstage.llm.Message {
        val llm = ScriptedLlm(script(text("done")))
        var message: com.eggman.backstage.llm.Message? = null
        runTest {
            val env = FakeEnv(this, llm)
            env.settings.setVisionSupported(env.settings.provider, vision)
            AgentControllerImpl(env, StandardTestDispatcher(testScheduler)).submit(TaskRequest("describe", Source.CHAT, attachments = attachments)).await()
            message = llm.requests.first().messages.first()
        }
        return message!!
    }

    @Test fun aModelWithVisionGetsThePicture() {
        val message = firstMessage(vision = true)
        assertEquals(listOf(Part.Image("QUJD", "image/jpeg")), message.parts.filterIsInstance<Part.Image>())
        assertTrue(message.text.contains("[picture a.jpg] [image attached]"))
        assertTrue(message.text.contains("[picture b.jpg] [attachment that cannot be read]"))
        assertFalse(message.text.contains("QUJD") || message.text.contains("base64"))
    }

    @Test fun aModelWithoutVisionIsTold() {
        val message = firstMessage(vision = false)
        assertFalse(message.hasImage)
        assertTrue(message.text.contains("this model cannot see it"))
        assertFalse(message.text.contains("QUJD"))
    }

    @Test fun theHistoryKeepsNoPictures() {
        val stored = TaskRecordCodec.encodeRequest(TaskRequest("describe", Source.CHAT, attachments = attachments)).toString()
        assertFalse(stored.contains("QUJD"))
        assertTrue(stored.contains("a.jpg (image"))
    }
}
