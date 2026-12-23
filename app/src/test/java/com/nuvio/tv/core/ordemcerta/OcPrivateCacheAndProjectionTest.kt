package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class OcPrivateCacheAndProjectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val q = OcQuery(OcKind.GROUPS)
    private val v = "a".repeat(64)
    private val s = "b".repeat(64)
    private fun obj(s:String)=JsonParser.parseString(s).asJsonObject
    private fun snapshot()=OcSnapshot(v,s,obj("""{"name":"TMDB","notice":"Credit"}"""),listOf(obj("""{"id":"g","title":"Universe"}""")),null)
    // Mock binding only; real encryption is Android Keystore and requires device gate.
    private val codec = object:OcCacheCipher {
        override fun seal(aad:String,plain:String)=aad+"|"+plain.reversed()
        override fun open(aad:String,sealed:String):String {
            require(sealed.startsWith(aad+"|"));return sealed.substringAfter('|').reversed()
        }
    }
    @Test fun durableProfileAndQueryIsolation() {
        val root=temp.newFolder()
        OcPrivateFileCache(root,codec).write("a",q,snapshot())
        val reopened=OcPrivateFileCache(root,codec)
        assertEquals(v,reopened.read("a",q)?.version)
        assertNull(reopened.read("b",q))
        assertNull(reopened.read("a",OcQuery(OcKind.JOURNEYS)))
        reopened.clearProfile("a");assertNull(reopened.read("a",q))
    }
    @Test fun swappedOrDamagedFileRejected() {
        val root=temp.newFolder()
        val cache=OcPrivateFileCache(root,codec)
        cache.write("a",q,snapshot());cache.write("b",q,snapshot())
        val files=root.walkTopDown().filter{it.isFile}.toList()
        files[0].copyTo(files[1],overwrite=true)
        assertTrue(cache.read("a",q)==null || cache.read("b",q)==null)
        files.forEach{it.writeText("corrupt")}
        assertNull(cache.read("a",q));assertNull(cache.read("b",q))
    }
    @Test fun failedSealKeepsPreviousVersion() {
        val root=temp.newFolder()
        OcPrivateFileCache(root,codec).write("a",q,snapshot())
        val broken=object:OcCacheCipher {
            override fun seal(aad:String,plain:String):String=error("failure")
            override fun open(aad:String,sealed:String)=codec.open(aad,sealed)
        }
        assertTrue(runCatching{OcPrivateFileCache(root,broken).write("a",q,snapshot().copy(version="c".repeat(64)))}.isFailure)
        assertEquals(v,OcPrivateFileCache(root,codec).read("a",q)?.version)
    }
    @Test fun consumerReopensOnlyAuthorizedCache() {
        val root=temp.newFolder()
        OcPrivateFileCache(root,codec).write("a",q,snapshot())
        val c=OcContractConsumer(OcMockTransport{_,_,_,_,_->OcResponse(503,"application/json","{}")},OcPrivateFileCache(root,codec))
        assertTrue((c.load(OcSession("a",true),q) as OcResult.Ready).stale)
        assertEquals(OcResult.AuthRequired,c.load(OcSession("a",false),q))
        assertEquals(OcResult.Unavailable,c.load(OcSession("b",true),q))
    }
    @Test fun placeholderAndExactArt() {
        val x=obj("""{"entryId":"1","title":"Film","year":2020,"position":1,"art":{"poster":"https://image.tmdb.org/t/p/w500/a.jpg","logo":"https://evil.invalid/a","episodeStill":"https://image.tmdb.org/t/p/w500/a.jpg"}}""")
        val c=ocCard(x,OcKind.DETAIL)!!
        assertEquals("2020",c.year);assertNotNull(c.poster);assertNull(c.logo);assertNull(c.still);assertNull(c.navigation)
    }
    @Test fun focusSurvivesReorderingAndFallsBack() {
        val a=OcCardModel("a","A");val b=OcCardModel("b","B")
        assertEquals("a",ocFocusAfterUpdate(listOf(b,a),"a"))
        assertEquals("b",ocFocusAfterUpdate(listOf(b),"a"))
        assertNull(ocFocusAfterUpdate(emptyList(),"a"))
    }
    @Test fun universeUsesServerOrderAndVersion() {
        val g=snapshot().copy(items=listOf(obj("""{"id":"g","title":"G","journeyIds":["j2","j1"]}""")))
        val j=snapshot().copy(items=listOf(obj("""{"variantId":"j1","parentUniverseId":"g","title":"One"}"""),obj("""{"variantId":"j2","parentUniverseId":"g","title":"Two"}""")))
        assertEquals(listOf("j2","j1"),ocUniverseJourneys(g,j,"g").map{it.id})
        assertTrue(ocUniverseJourneys(g,j.copy(version="c".repeat(64)),"g").isEmpty())
    }
    @Test fun explicitContinuityRefocusesSameCard() {
        assertTrue(ocShouldRestoreFocus("a","a",2,1))
        assertFalse(ocShouldRestoreFocus("a","a",2,2))
        assertTrue(ocShouldRestoreFocus("a","b",2,2))
        assertFalse(ocShouldRestoreFocus(null,"a",2,1))
    }
    @Test fun cachedArtworkAcceptsOnlyExactTmdbPaths() {
        val good="https://image.tmdb.org/t/p/w500/a.jpg"
        assertEquals(good,ocArt(good))
        assertNull(ocArt("http://image.tmdb.org/t/p/w500/a.jpg"))
        assertNull(ocArt("https://image.tmdb.org.evil.invalid/t/p/w500/a.jpg"))
        assertNull(ocArt(good+"?token=bad"))
        assertNull(ocArt("file:///private/a.jpg"))
    }
}
