package com.jarvis.core.online

import com.jarvis.core.agent.AliasKeyValueBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class OnlineFakeBackend : AliasKeyValueBackend {
    private val map = LinkedHashMap<String, String>()
    override fun getAllEntries(): Map<String, String> = map.toMap()
    override fun putString(key: String, value: String) { map[key] = value }
    override fun removeKey(key: String) { map.remove(key) }
}

class OnlineMcpPolicyTest {
    @Test
    fun masterToggleDefaultsOffAndBlocksAllRequests() {
        val store = OnlineMcpConfigStore(OnlineFakeBackend())
        assertFalse(store.isOnlineEnabled())
        val client = OnlineMcpClient(store)

        val decision = client.requestApproval(OnlineMcpPolicy.createSearchRequest("weather Belgaum"))
        assertFalse(decision.allowed)
        assertNull(client.pendingRequest.value)
    }

    @Test
    fun enforcesHttpsOnlyAndBlocksPrivateSsrfHosts() {
        assertFalse(OnlineMcpPolicy.validateRequest(true, "http://example.com").allowed)
        assertFalse(OnlineMcpPolicy.validateRequest(true, "https://localhost:8080/api").allowed)
        assertFalse(OnlineMcpPolicy.validateRequest(true, "https://127.0.0.1/secret").allowed)
        assertFalse(OnlineMcpPolicy.validateRequest(true, "https://192.168.1.5/admin").allowed)
        assertFalse(OnlineMcpPolicy.validateRequest(true, "https://10.0.0.1/internal").allowed)
        assertFalse(OnlineMcpPolicy.validateRequest(true, "https://169.254.169.254/latest/meta-data").allowed)
        assertTrue(OnlineMcpPolicy.validateRequest(true, "https://api.duckduckgo.com/?q=hi").allowed)
    }

    @Test
    fun stagesApprovalShowsNoAttachedPrivateDataAndAllowsDeny() {
        val store = OnlineMcpConfigStore(OnlineFakeBackend())
        store.setOnlineEnabled(true)
        val client = OnlineMcpClient(store)

        val req = OnlineMcpPolicy.createFetchRequest("https://example.org/docs")
        val decision = client.requestApproval(req)
        assertTrue(decision.allowed)
        val pending = client.pendingRequest.value
        assertNotNull(pending)
        assertTrue(pending!!.attachedContextSummary.contains("no voiceprint", ignoreCase = true))

        client.denyPending()
        assertNull(client.pendingRequest.value)
        assertFalse(client.lastResult.value!!.ok)
    }

    @Test
    fun stripsScriptsTagsAndTruncatesHtml() {
        val html = "<html><head><style>body{color:red}</style></head><body>" +
            "<script>alert(1)</script><h1>Hello &amp; Welcome</h1><p>Test</p></body></html>"
        assertEquals("Hello & Welcome Test", OnlineMcpPolicy.stripHtmlAndCap(html))

        val longText = "a".repeat(500)
        assertTrue(OnlineMcpPolicy.stripHtmlAndCap(longText, maxChars = 100).contains("(truncated)"))
    }

    @Test
    fun workspaceConfigPersistsWithoutHardcodedSecrets() {
        val backend = OnlineFakeBackend()
        val store = OnlineMcpConfigStore(backend)
        assertFalse(store.workspaceConfig.value.isConfigured)

        store.saveWorkspaceConfig("12345.apps.googleusercontent.com", "https://mcp.example.com/workspace")
        val reloaded = OnlineMcpConfigStore(backend)
        assertTrue(reloaded.workspaceConfig.value.isConfigured)
        assertEquals("12345.apps.googleusercontent.com", reloaded.workspaceConfig.value.oauthClientId)

        reloaded.clearWorkspaceConfig()
        assertFalse(reloaded.workspaceConfig.value.isConfigured)
    }
}
