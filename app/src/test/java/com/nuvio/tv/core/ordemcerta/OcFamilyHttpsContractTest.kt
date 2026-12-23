package com.nuvio.tv.core.ordemcerta

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcFamilyHttpsContractTest {
    private val origin = "https://offline-fixture.invalid/".toHttpUrl()
    private val version = "b".repeat(64)

    @Test
    fun mapsTypedSchema2CallsOnlyToFamilyReadPaths() {
        val lookup = OcQuery(OcKind.LOOKUP, provider = "tmdb", type = "episode", id = "1", season = 2, episode = 3)
        val filters = lookup.parameters(20, 10, version)
        val url = checkNotNull(ocFamilyReadUrl(origin, lookup.kind, null, filters, version))
        assertEquals(OC_FAMILY_PATH + "/lookup", url.encodedPath)
        assertEquals("20", url.queryParameter("offset"))
        assertEquals("3", url.queryParameter("episode"))
        assertEquals(version, url.queryParameter("version"))
        assertNull(ocFamilyReadUrl(origin, lookup.kind, null, filters + ("token" to "synthetic"), version))
        assertNull(ocFamilyReadUrl(origin, lookup.kind, null, filters + ("season" to "1000"), version))
        assertNull(ocFamilyReadUrl(origin, lookup.kind, null, filters + ("version" to "a".repeat(64)), version))
        assertNull(ocFamilyReadUrl(origin, OcKind.DETAIL, "../admin", OcQuery(OcKind.GROUPS).parameters(0, 1, version), version))
        assertNull(ocFamilyReadUrl("http://offline-fixture.invalid/".toHttpUrl(), lookup.kind, null, filters, version))
    }

    @Test
    fun publicClientRequiresS256EvidenceAndExplicitCleanHttpsEndpoints() {
        val authorize = origin.resolve("/synthetic-authorize")!!
        val token = origin.resolve("/synthetic-token")!!
        val callback = origin.resolve("/synthetic-app-link")!!
        assertFalse(OcOAuthRegistration(authorize, token, "fixture", callback, origin, false).usable())
        assertFalse(OcOAuthRegistration(authorize, token, "fixture", callback.newBuilder().query("q=1").build(), origin, true).usable())
        assertTrue(OcOAuthRegistration(authorize, token, "fixture", callback, origin, true).usable())
        assertNull(OcOpaqueSession.fromTokenResponse("""{"access_token":"synthetic.jwt.signature","token_type":"Bearer","expires_in":60}"""))
    }

    @Test
    fun managedOAuthResourceIsExplicitBoundAndCarriedInBothRequests() {
        val authorize = origin.resolve("/synthetic-authorize")!!
        val token = origin.resolve("/synthetic-token")!!
        val callback = origin.resolve("/synthetic-app-link")!!
        val resource = origin.resolve(OC_FAMILY_PATH)!!
        val registration = OcOAuthRegistration(authorize, token, "fixture", callback, resource, true)
        assertTrue(registration.matchesOrigin(origin))
        assertFalse(registration.matchesOrigin("https://other-fixture.invalid/".toHttpUrl()))
        assertFalse(OcOAuthRegistration(authorize, token, "fixture", callback, origin.resolve("/admin/api")!!, true).usable())
        assertFalse(OcOAuthRegistration(authorize, token, "fixture", callback, resource.newBuilder().query("x=1").build(), true).usable())
        val authorization = registration.authorizationUrl("synthetic-state", "synthetic-challenge")
        assertEquals(resource.toString(), authorization.queryParameter("resource"))
        assertEquals("S256", authorization.queryParameter("code_challenge_method"))
        val form = registration.tokenForm("synthetic-code", "synthetic-verifier")
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals(resource.toString(), fields["resource"])
        assertEquals("synthetic-verifier", fields["code_verifier"])
        assertFalse(fields.containsKey("client_secret"))
    }

    @Test
    fun acceptsDocumentedOpaquePrefixWithoutAcceptingJwtOrHeaderInjection() {
        assertTrue(ocOpaqueTokenAllowed("oauth:" + "x".repeat(32)))
        assertTrue(ocOpaqueTokenAllowed("x".repeat(32)))
        assertFalse(ocOpaqueTokenAllowed("oauth:" + "x".repeat(32) + "\r\nX-Fake: yes"))
        assertFalse(ocOpaqueTokenAllowed("oauth:synthetic.jwt.signature"))
        assertFalse(ocOpaqueTokenAllowed("oauth:short"))
        assertFalse(ocOpaqueTokenAllowed("other:" + "x".repeat(32)))
    }
}
