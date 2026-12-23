package com.nuvio.tv.core.ordemcerta

import org.junit.Assert.*
import org.junit.Test

class OcEditorialTaxonomyTest {
    @Test fun realCatalogIdsAreUniqueAndAssigned() {
        assertEquals(116, OcEditorialCategory.classifiedIds().size)
        assertEquals(OcEditorialCategory.HEROES, OcEditorialCategory.forId("marvel"))
        assertEquals(OcEditorialCategory.HORROR, OcEditorialCategory.forId("conjuring"))
        assertEquals(OcEditorialCategory.ANIME, OcEditorialCategory.forId("naruto"))
        assertEquals(OcEditorialCategory.BRAZIL, OcEditorialCategory.forId("cidade-de-deus"))
        assertNull(OcEditorialCategory.forId("unknown"))
    }

    @Test fun continuityMapDoesNotBecomeAWholeChronology() {
        assertEquals("multiple", ocMenuPresentationPartition("marvel", true, 18))
        assertEquals("multiple", ocMenuPresentationPartition("dc", true, 13))
        assertEquals("recommended", ocMenuPresentationPartition("fast-furious", true, 2))
        assertEquals("single", ocMenuPresentationPartition("rocky-creed", false, 1))
        assertEquals("multiple", ocMenuPresentationPartition("new-universe", false, 3))
    }
}
