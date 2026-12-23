package com.jarvis.core

import com.jarvis.core.service.NodePruner
import com.jarvis.core.service.RawUiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NodePrunerTest {
    @Test
    fun stripsEmptyNonInteractiveContainers() {
        val raw = listOf(
            RawUiNode("", "container", 0, 0, isInteractive = false),
            RawUiNode("Open Settings", "button", 540, 1200, isInteractive = true),
            RawUiNode("Wi-Fi", "textview", 200, 400, isInteractive = false)
        )
        val pruned = NodePruner.prune(raw)
        assertEquals(2, pruned.nodes.size)
        assertEquals("Open Settings", pruned.nodes[0].label)
        assertEquals(1, pruned.nodes[0].sourceIndex)
        assertEquals(2, pruned.nodes[1].sourceIndex)
        assertTrue(pruned.estimatedTokens <= NodePruner.MAX_TOKENS)
    }

    @Test
    fun strictlyCapsOutputUnder1024Tokens() {
        val hugeTree = List(400) { idx ->
            RawUiNode(
                label = "Very long interactive item label number $idx with extra words",
                role = "button",
                cx = idx,
                cy = idx * 2,
                isInteractive = true
            )
        }
        val pruned = NodePruner.prune(hugeTree)
        assertTrue(
            "Estimated tokens (${pruned.estimatedTokens}) must stay <= ${NodePruner.MAX_TOKENS}",
            pruned.estimatedTokens <= NodePruner.MAX_TOKENS
        )
        assertTrue(pruned.json.startsWith("[") && pruned.json.endsWith("]"))
    }
}
