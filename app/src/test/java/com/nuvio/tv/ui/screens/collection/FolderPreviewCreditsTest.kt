package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.core.tmdb.TmdbEnrichment
import com.nuvio.tv.domain.model.MetaCastMember
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderPreviewCreditsTest {
    private val actor = MetaCastMember("Elenco", photo = "portrait")
    private val enrichment = TmdbEnrichment(
        localizedTitle = null, description = null, genres = emptyList(), backdrop = null,
        logo = null, poster = null, directorMembers = emptyList(), writerMembers = emptyList(),
        castMembers = listOf(actor), releaseInfo = null, rating = null, runtimeMinutes = null,
        director = listOf("Criação mapeada no campo legado"), writer = emptyList(),
        productionCompanies = emptyList(), networks = emptyList(), ageRating = null,
        status = null, countries = null, language = null, collectionId = null, collectionName = null,
        episodeCount = 10
    )

    @Test
    fun keepsPortraitCountAndOriginalCreditsInsteadOfInferringRolesFromLegacyField() {
        val preview = enrichment.copy(creators = listOf("Criação real")).toFolderPreviewCredits("logo-pt")
        assertEquals("Criação real", preview.creator)
        assertNull(preview.director)
        assertEquals(listOf(actor), preview.cast)
        assertEquals(10, preview.episodeCount)
        assertEquals("logo-pt", preview.logo)
    }

    @Test
    fun seriesCanHaveDistinctCreatorAndDirector() {
        val preview = enrichment.copy(creators = listOf("Criação"), directors = listOf("Direção"))
            .toFolderPreviewCredits(null)
        assertEquals("Criação", preview.creator)
        assertEquals("Direção", preview.director)
        assertNull(preview.logo)
    }

    @Test
    fun directorPortraitComesBeforeTwoActorsWithoutDuplicatingPeople() {
        val director = MetaCastMember("Director", photo = "director-photo")
        val first = MetaCastMember("First", photo = "first-photo")
        val second = MetaCastMember("Second")
        val third = MetaCastMember("Third")
        val credits = enrichment.copy(directors = listOf("Director"), directorMembers = listOf(director),
            castMembers = listOf(director, first, second, third)).toFolderPreviewCredits()
        val portraits = folderPortraits(credits, null)
        assertEquals(listOf(director, first, second), portraits.map { it.member })
        assertEquals(com.nuvio.tv.R.string.cast_role_director, portraits.first().role)
        assertEquals(com.nuvio.tv.R.string.danplus_folder_actor, portraits[1].role)
    }

    @Test
    fun noDirectorDoesNotInventOneAndMissingPhotoKeepsRealName() {
        val credits = FolderPreviewCredits(cast = listOf(actor))
        assertEquals(listOf(actor), folderPortraits(credits, null).map { it.member })
        assertEquals("Actual director", folderPortraits(credits, "Actual director").first().member.name)
        assertNull(folderPortraits(credits, "Actual director").first().member.photo)
    }
}
