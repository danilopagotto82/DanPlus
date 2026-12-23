package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonObject

/** The reviewed fixture can exercise the shared decoder but has no navigation or artwork. */
internal class OcCompactFixture private constructor(
    val catalog: OcIsolatedCatalog,
    val occurrences: Map<OcNavigation, List<String>>,
    val entries: Map<String, JsonObject>
) {
    companion object {
        internal const val MANIFEST = "68aa950b817b74c42eb5382e3fdab879e31bb450f1a233d90ff7ac25355b473c"

        fun read(session: OcSession, manifest: ByteArray, snapshot: ByteArray): OcCompactFixture {
            require(session.authorized && session.profileId.isNotBlank())
            val header = OcCompactManifest.read(manifest, setOf(MANIFEST), fixture = true)
            val editorial = OcCompactEditorial.read(header, snapshot)
            return OcCompactFixture(editorial.catalog(session.profileId), editorial.occurrences, editorial.fixtureEntries())
        }
    }
}
