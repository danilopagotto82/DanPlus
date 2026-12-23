package com.nuvio.tv.core.scout.ask

import org.junit.Assert.*
import org.junit.Test

class AskR09PolicyTest {
    @Test fun localSubnetOnlyAndNoPublicOrVpnAddress() {
        assertTrue(AskLanAddress.privateIpv4("192.168.1.10"))
        assertTrue(AskLanAddress.privateIpv4("172.16.0.1"))
        assertTrue(AskLanAddress.privateIpv4("172.31.255.254"))
        assertTrue(AskLanAddress.privateIpv4("10.1.2.3"))
        listOf("127.0.0.1","169.254.1.1","100.64.1.1","8.8.8.8","172.32.0.1","192.168.1.999","192.168.01.2").forEach {
            assertFalse(AskLanAddress.privateIpv4(it))
        }
        assertTrue(AskLanAddress.sameSubnet("192.168.1.10","192.168.1.11",24))
        assertFalse(AskLanAddress.sameSubnet("192.168.1.10","192.168.2.11",24))
        assertFalse(AskLanAddress.sameSubnet("192.168.1.10","8.8.8.8",0))
    }
    @Test fun economyCandidatesDontAuthorizePaidOrCustomProviders() {
        val all = AskProvider.entries.toSet()
        val candidates = AskEgressPolicy.economicCandidates(all, AskProvider.GROQ)
        assertEquals(listOf(AskProvider.GROQ, AskProvider.GEMINI), candidates)
        assertTrue(candidates.size <= AskEgressPolicy.MAX_ECONOMIC_PROVIDERS)
        assertTrue(AskEgressPolicy.economicCandidates(setOf(AskProvider.CLAUDE, AskProvider.CHATGPT), null).isEmpty())
    }
    @Test fun zeroBudgetPermitsOnlyExplicitBuiltInMetadata() {
        val config = AskConfig(AskProvider.GEMINI, "synthetic-fixture")
        val normal = AskConnectors.modelsRequest(config)
        val validation = AskConnectors.modelsRequest(config, credentialValidation = true)
        assertFalse(AskEgressPolicy.allows(normal))
        assertTrue(AskEgressPolicy.allows(validation))
        assertFalse(AskEgressPolicy.allows(validation.copy(body = "{}")))
        assertFalse(AskEgressPolicy.allows(validation.copy(url = "https://foreign.example.org/models")))
        assertFalse(AskEgressPolicy.allows(validation.copy(url = validation.url + "?x=1")))
        assertFalse(AskEgressPolicy.allows(validation.copy(headers = emptyMap())))
        assertFalse(AskEgressPolicy.allows(AskConnectors.modelsRequest(
            AskConfig(AskProvider.OTHER, "fixture", baseUrl = "https://custom.example.org"),
            credentialValidation = true)))
    }
}
