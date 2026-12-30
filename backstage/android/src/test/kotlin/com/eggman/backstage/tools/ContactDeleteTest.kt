package com.eggman.backstage.tools

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactDeleteTest {
    private var numbers = listOf("+49 170 1", "030 2")
    private val base = ToolsTest.FakeDeviceControl(setOf("contacts", "contacts_delete"))
    private val control = object : DeviceControl by base {
        override fun contact(id: String) = Contact("Anna\nK", numbers, listOf("a@example.com"), id).takeIf { id == "5/key" }
        override fun deleteContact(id: String) = true.also { base.calls += "delete $id" }
    }
    private class Services(override val deviceControl: DeviceControl) : com.eggman.backstage.testutil.FakeServices(), DeviceControlProvider
    private val registry = ToolRegistry.default()
    private fun run(args: String, hooks: AgentHooks?) = runBlocking { registry.execute(TestToolContext(services = Services(control), hooks = hooks), "contact_delete", JSONObject(args)) }

    @Test fun theQuestionShowsTheNameAndEveryNumber() {
        val hooks = RecordingHooks()
        assertFalse(run("""{"id":"5/key","name":"Anna K"}""", hooks).isError)
        assertEquals("irreversible:Delete the contact “Anna K” (+49 170 1, 030 2, a@example.com)? This cannot be undone.", hooks.asked.single())
        assertEquals(listOf("delete 5/key"), base.calls)
    }

    @Test fun nothingIsDeletedWithoutApprovalOrWithTheWrongId() {
        assertTrue(run("""{"id":"5/key","name":"Anna K"}""", RecordingHooks(approve = false)).isError)
        assertTrue(run("""{"id":"5/key","name":"Anna K"}""", null).isError)
        val hooks = RecordingHooks()
        assertTrue(run("""{"id":"5/key","name":"Bob"}""", hooks).isError)
        assertTrue(run("""{"id":"6/key","name":"Anna K"}""", hooks).isError)
        numbers = List(500) { "+49 170 $it" }
        assertTrue(run("""{"id":"5/key","name":"Anna K"}""", hooks).isError)
        assertTrue(hooks.asked.isEmpty() && base.calls.isEmpty())
    }

    @Test fun offeredOnlyWithItsPermissionAndNeverToADirectCaller() {
        fun names(caps: Set<String>) = registry.forAgent(ToolRegistry.Availability.of(Services(ToolsTest.FakeDeviceControl(caps)), false, true, false)).map { it.name }
        assertFalse("contact_delete" in names(setOf("contacts")))
        assertTrue("contact_delete" in names(setOf("contacts", "contacts_delete")))
        assertFalse(registry.forMcp(ToolRegistry.Availability(desktop = false, deviceCapabilities = setOf("contacts_delete"))).any { it.name == "contact_delete" })
    }
}
