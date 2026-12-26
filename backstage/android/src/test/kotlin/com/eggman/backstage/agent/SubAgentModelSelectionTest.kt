package com.eggman.backstage.agent

import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Provider
import com.eggman.backstage.data.Settings
import org.junit.Assert.*
import org.junit.Test

class SubAgentModelSelectionTest {
    @Test fun sameMainDefaultAndPerProviderHelperModel() {
        val settings = Settings(MemoryStore()).apply {
            provider = Provider.ANTHROPIC
            setApiKey(Provider.ANTHROPIC, "private-anthropic-key")
            setApiKey(Provider.OPENAI, "private-openai-key")
            setCustomModels(Provider.OPENAI, listOf("configured-helper"))
        }
        val main = settings.providerConfig()
        assertEquals(main, settings.subAgentConfig(main, null, null))
        settings.setSubAgentModel(Provider.ANTHROPIC, "claude-opus-5")
        assertEquals("claude-opus-5", settings.subAgentConfig(main, null, null).model)
        val child = settings.subAgentConfig(main, "configured-helper", "openai")
        assertEquals(Provider.OPENAI, child.provider)
        assertEquals("configured-helper", child.model)
        assertEquals("private-openai-key", child.apiKey)
    }

    @Test fun unknownModelOrUnconfiguredProviderReportsChoicesWithoutKeys() {
        val settings = Settings(MemoryStore()).apply {
            provider = Provider.ANTHROPIC
            setApiKey(Provider.ANTHROPIC, "private-test-key")
        }
        val main = settings.providerConfig()
        val providerFailure = assertThrows(IllegalArgumentException::class.java) {
            settings.subAgentConfig(main, null, "openai")
        }
        val modelFailure = assertThrows(IllegalArgumentException::class.java) {
            settings.subAgentConfig(main, "unknown", null)
        }
        assertTrue(providerFailure.message!!.contains("anthropic"))
        assertTrue(modelFailure.message!!.contains(main.model))
        assertFalse((providerFailure.message + modelFailure.message).contains("private-test-key"))
    }
}
