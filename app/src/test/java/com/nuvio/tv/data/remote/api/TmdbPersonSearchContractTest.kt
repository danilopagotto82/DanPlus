package com.nuvio.tv.data.remote.api

import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.http.GET
import retrofit2.http.Query

class TmdbPersonSearchContractTest {
    @Test
    fun endpointUsesExistingRetrofitClientAndTypedQueries() {
        val method = TmdbApi::class.java.methods.single { it.name == "searchPeople" }
        assertEquals("search/person", method.getAnnotation(GET::class.java)?.value)
        val queries = method.parameterAnnotations.flatMap { it.filterIsInstance<Query>() }.map { it.value }
        assertEquals(listOf("api_key", "query", "language", "include_adult", "page"), queries)
    }

    @Test
    fun responsePreservesIdentityPaginationAndAdultEvidence() {
        val adapter = Moshi.Builder().build().adapter(TmdbPersonSearchResponse::class.java)
        val page = requireNotNull(adapter.fromJson("""{"page":2,"total_pages":3,"results":[{"id":42,"name":"Pessoa","original_name":"Person","profile_path":"/profile.jpg","known_for_department":"Acting","adult":false}]}"""))
        assertEquals(2, page.page)
        assertEquals(3, page.totalPages)
        val person = requireNotNull(page.results).single()
        assertEquals(42, person.id)
        assertEquals("Pessoa", person.name)
        assertEquals("Person", person.originalName)
        assertEquals("/profile.jpg", person.profilePath)
        assertEquals("Acting", person.knownForDepartment)
        assertEquals(false, person.adult)
    }

    @Test
    fun missingAdultEvidenceRemainsUnknownRatherThanAllowed() {
        val adapter = Moshi.Builder().build().adapter(TmdbPersonSearchResponse::class.java)
        val page = requireNotNull(adapter.fromJson("""{"results":[{"id":43,"name":"Outra pessoa"}]}"""))
        assertNull(page.page)
        assertNull(page.totalPages)
        assertNull(requireNotNull(page.results).single().adult)
    }
}
