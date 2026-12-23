package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class OcContractConsumerTest {
    private val a = OcSession("a", true)
    private val b = OcSession("b", true)
    private val q = OcQuery(OcKind.GROUPS)
    private val v = "a".repeat(64)
    private val s = "b".repeat(64)
    private fun page(offset: Int, limit: Int, total: Int, version: String = v, entries: String? = null, extra: String = ""): OcResponse {
        val items = entries ?: (offset until minOf(offset + limit, total)).joinToString(",") { """{"id":"g$it","title":"Group $it"}""" }
        val next = if (offset + limit < total) (offset + limit).toString() else "null"
        return OcResponse(200, "application/json; charset=utf-8",
            """{"schemaVersion":2,"version":"$version","sourceVersion":"$s","distributionApproved":false,"total":$total,"offset":$offset,"limit":$limit,"nextOffset":$next,"items":[$items],"attribution":{"name":"TMDB","notice":"Credit"}$extra}""")
    }
    @Test fun revocationDuringPageAndStaleVersionCannotPublish() {
        var live = true
        val cache = OcMemoryCache()
        val revoked = OcContractConsumer(OcMockTransport { _,_,o,l,_ ->
            live = false
            page(o,l,1)
        },cache)
        assertEquals(OcResult.AuthRequired, revoked.load(a,q) { live })
        assertNull(cache.read(a.profileId,q))
        val ok = OcContractConsumer(OcMockTransport { _,_,o,l,_ -> page(o,l,1) },cache)
        assertTrue(ok.load(a,q) is OcResult.Ready)
        val down = OcContractConsumer(OcMockTransport { _,_,_,_,_ -> OcResponse(503,"","") },cache)
        assertEquals(OcResult.AuthRequired, down.load(a,q) { it != v })
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun transportCancellationPropagates() {
        OcContractConsumer { _,_,_,_,_ -> throw java.util.concurrent.CancellationException() }.load(a,q)
    }

    @Test fun pagesPinVersion() {
        val calls = mutableListOf<String?>()
        val c = OcContractConsumer { _, _, o, l, ver -> calls.add(ver); page(o,l,21) }
        assertEquals(21,(c.load(a,q) as OcResult.Ready).snapshot.items.size)
        assertEquals(listOf(null,v),calls)
    }
    @Test fun conflictRestartsWithoutMixing() {
        var n = 0
        val new = "c".repeat(64)
        val c = OcContractConsumer { _, _, o,l,ver ->
            n++
            when(n) {
                1 -> page(o,l,21)
                2 -> OcResponse(409,"application/json","{}")
                else -> { if(o==0) assertNull(ver) else assertEquals(new,ver); page(o,l,21,new) }
            }
        }
        assertEquals(new,(c.load(a,q) as OcResult.Ready).snapshot.version)
        assertEquals(4,n)
    }
    @Test fun conflictBounded() {
        var n=0
        val c=OcContractConsumer { _,_,_,_,_-> n++; OcResponse(409,"application/json","{}") }
        assertEquals(OcResult.Unavailable,c.load(a,q)); assertEquals(2,n)
    }
    @Test fun oversizedPageShrinks() {
        val sizes=mutableListOf<Int>()
        val c=OcContractConsumer { _,_,o,l,_-> sizes.add(l); if(l>5) OcResponse(413,"application/json","{}") else page(o,l,1) }
        assertTrue(c.load(a,q) is OcResult.Ready); assertEquals(listOf(20,10,5),sizes)
    }
    @Test fun cacheIsolatedAndDetached() {
        var down=false
        val c=OcContractConsumer { _,_,o,l,_-> if(down) OcResponse(503,"application/json","{}") else page(o,l,1) }
        val first=c.load(a,q) as OcResult.Ready
        first.snapshot.items[0].addProperty("id","tampered")
        down=true
        val cached=c.load(a,q) as OcResult.Ready
        assertTrue(cached.stale); assertEquals("g0",cached.snapshot.items[0].get("id").asString)
        assertEquals(OcResult.Unavailable,c.load(b,q))
        c.clearProfile("a"); assertEquals(OcResult.Unavailable,c.load(a,q))
    }
    @Test fun unauthenticatedNeverCallsTransport() {
        val c=OcContractConsumer { _,_,_,_,_-> error("must not call") }
        assertEquals(OcResult.AuthRequired,c.load(a.copy(authorized=false),q))
        assertTrue(ORDEM_CERTA_NATIVE_HOMOLOGATED)
    }
    @Test fun accessRedirectNeverParsed() {
        val c=OcContractConsumer { _,_,_,_,_-> OcResponse(302,"text/html","<html>login</html>") }
        assertEquals(OcResult.AuthRequired,c.load(a,q))
    }
    @Test fun html200Rejected() {
        val c=OcContractConsumer { _,_,_,_,_-> OcResponse(200,"text/html","<html>login</html>") }
        assertEquals(OcResult.Unavailable,c.load(a,q))
    }
    @Test fun inconsistentSnapshotRejected() {
        val c=OcContractConsumer { _,_,o,l,_-> page(o,l,21,if(o==0) v else "c".repeat(64)) }
        assertEquals(OcResult.Unavailable,c.load(a,q))
    }
    @Test fun episodeIdentityAndReference() {
        val e=JsonParser.parseString("""{"type":"episode","precision":"episode","ids":{"imdb":"tt123"},"season":1,"episode":2,"navigation":{"type":"series","id":"tt123","season":1,"episode":2}}""").asJsonObject
        assertEquals(OcNavigation("series","tt123",1,2),ocNavigation(e))
        e.getAsJsonObject("navigation").addProperty("episode",3)
        assertNull(ocNavigation(e))
        e.add("navigation",com.google.gson.JsonNull.INSTANCE)
        assertNull(ocNavigation(e))
    }
    @Test fun exactQueryAndNoVideoSource() {
        val query=OcQuery(OcKind.LOOKUP,provider="imdb",type="episode",id="tt123",season=1,episode=2)
        assertEquals("$OC_BASE/lookup",query.path)
        assertEquals("2",query.parameters(0,20,null)["episode"])
        assertThrows(IllegalArgumentException::class.java) { query.copy(episode=null) }
    }
    @Test fun occurrenceNotContentIdentity() {
        val items=listOf("one","two").map { JsonParser.parseString("""{"entryId":"$it","contentId":"same"}""").asJsonObject }
        val snap=OcSnapshot(v,s,com.google.gson.JsonObject(),items,null)
        assertEquals("two",ocNextOccurrence(snap,"one")?.get("entryId")?.asString)
        assertNull(ocNextOccurrence(snap,"two"))
    }
    @Test fun explicitDefaultOnly() {
        fun hit(yes:Boolean)=JsonParser.parseString("""{"defaultForDetails":$yes}""").asJsonObject
        assertNull(ocDefaultForDetails(listOf(hit(false))))
        assertNotNull(ocDefaultForDetails(listOf(hit(true),hit(false))))
        assertNull(ocDefaultForDetails(listOf(hit(true),hit(true))))
    }
    @Test fun staleCacheRejectsInvalidOrDuplicateItemsAndMissingAttribution() {
        val cache=OcMemoryCache()
        val c=OcContractConsumer(OcMockTransport{_,_,_,_,_->OcResponse(503,"application/json","{}")},cache)
        fun obj(s:String)=JsonParser.parseString(s).asJsonObject
        val credit=obj("""{"name":"TMDB","notice":"Credit"}""")
        val item=obj("""{"id":"g","title":"Group"}""")
        val valid=OcSnapshot(v,s,credit,listOf(item),null)
        val invalid=listOf(valid.copy(items=listOf(item,item.deepCopy())),
            valid.copy(items=listOf(obj("""{"id":"g"}"""))),
            valid.copy(attribution=obj("""{"name":"TMDB"}""")),
            valid.copy(version="bad"))
        invalid.forEach {
            cache.write("a",q,it)
            assertEquals(OcResult.Unavailable,c.load(a,q))
        }
        cache.write("a",q,valid)
        assertTrue((c.load(a,q) as OcResult.Ready).stale)
        assertEquals(OcResult.Unavailable,c.load(b,q))
    }
    @Test fun staleCacheRejectsWrongLookupIdentityAndWrongChronology() {
        val cache=OcMemoryCache()
        val c=OcContractConsumer(OcMockTransport{_,_,_,_,_->OcResponse(503,"application/json","{}")},cache)
        fun obj(s:String)=JsonParser.parseString(s).asJsonObject
        val credit=obj("""{"name":"TMDB","notice":"Credit"}""")
        val entry=obj("""{"entryId":"e","contentId":"m","position":1,"title":"Film","reason":"Editorial","type":"movie","precision":"title","ids":{"imdb":"tt123"},"navigation":{"type":"movie","id":"tt123","season":null,"episode":null}}""")
        val detail=OcQuery(OcKind.DETAIL,variantId="r28:one")
        val snap=OcSnapshot(v,s,credit,listOf(entry),obj("""{"variantId":"r28:other","total":1}"""))
        cache.write("a",detail,snap)
        assertEquals(OcResult.Unavailable,c.load(a,detail))
        cache.write("a",detail,snap.copy(chronology=obj("""{"variantId":"r28:one","total":2}""")))
        assertEquals(OcResult.Unavailable,c.load(a,detail))
        cache.write("a",detail,snap.copy(chronology=obj("""{"variantId":"r28:one","total":1}""")))
        assertTrue(c.load(a,detail) is OcResult.Ready)
        val lookup=OcQuery(OcKind.LOOKUP,provider="imdb",type="movie",id="tt999")
        val hit=obj("""{"variantId":"r28:one","title":"Journey"}""").apply { add("current",entry) }
        cache.write("a",lookup,snap.copy(items=listOf(hit),chronology=null))
        assertEquals(OcResult.Unavailable,c.load(a,lookup))
    }
    @Test fun staleLookupRequiresScalarIdentity() {
        val cache=OcMemoryCache()
        val consumer=OcContractConsumer(OcMockTransport{_,_,_,_,_->OcResponse(503,"application/json","{}")},cache)
        fun obj(s:String)=JsonParser.parseString(s).asJsonObject
        val credit=obj("""{"name":"TMDB","notice":"Credit"}""")
        fun hit(ids:String)=obj("""{"variantId":"r28:one","title":"Journey","current":{"entryId":"e","contentId":"m","position":1,"title":"Film","reason":"Editorial","type":"movie","precision":"title","ids":$ids,"navigation":null}}""")
        val imdb=OcQuery(OcKind.LOOKUP,provider="imdb",type="movie",id="tt123")
        val tmdb=OcQuery(OcKind.LOOKUP,provider="tmdb",type="movie",id="42")
        for ((query,ids,valid) in listOf(
            Triple(imdb,"""{"imdb":["tt123"]}""",false),
            Triple(imdb,"""{"imdb":"tt123"}""",true),
            Triple(tmdb,"""{"tmdb":[42]}""",false),
            Triple(tmdb,"""{"tmdb":42}""",true),
            Triple(tmdb,"""{"tmdb":"42"}""",true))) {
            cache.write("a",query,OcSnapshot(v,s,credit,listOf(hit(ids)),null))
            assertEquals(valid,consumer.load(a,query) is OcResult.Ready)
        }
    }
}
