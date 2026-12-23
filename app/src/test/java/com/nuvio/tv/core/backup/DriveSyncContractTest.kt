package com.nuvio.tv.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSyncContractTest {
    @Test
    fun storedGrantRoundTripAndProfileIsolation() {
        val scope = DriveCinemaScope(
            driveAccount = "drive-account-01",
            appAccount = "owner-uuid-01",
            profile = "profile-remote-01"
        )
        val grant = DriveStoredGrant(
            actor = "actor-01",
            scope = scope,
            clientId = "synthetic-oauth-client-id",
            refresh = "synthetic-refresh-token",
            pin = "123456789012",
            automatic = true,
            lastSuccessfulSync = 1_700_000_000_000L,
            refreshProof = null
        )

        val decoded = DriveStoredGrant.decode(grant.encode())
        assertEquals(grant.actor, decoded.actor)
        assertEquals(grant.scope, decoded.scope)
        assertEquals(grant.clientId, decoded.clientId)
        assertEquals(grant.refresh, decoded.refresh)
        assertEquals(grant.pin, decoded.pin)
        assertEquals(grant.automatic, decoded.automatic)
        assertEquals(grant.lastSuccessfulSync, decoded.lastSuccessfulSync)
        assertNull(decoded.refreshProof)

        assertTrue(decoded.matches("actor-01", "owner-uuid-01", "profile-remote-01"))
        assertFalse(decoded.matches("other-actor", "owner-uuid-01", "profile-remote-01"))
        assertFalse(decoded.matches("actor-01", "other-owner", "profile-remote-01"))
        assertFalse(decoded.matches("actor-01", "owner-uuid-01", "profile-remote-02"))
    }

    @Test
    fun storedGrantRejectsShortPinAndBlankIdentityFields() {
        val shortPinJson = """
            {"actor":"a","drive":"d","owner":"o","profile":"p","client":"c","refresh":"r","pin":"123456"}
        """.trimIndent()
        val blankRefreshJson = """
            {"actor":"a","drive":"d","owner":"o","profile":"p","client":"c","refresh":"","pin":"123456789012"}
        """.trimIndent()
        val blankDriveJson = """
            {"actor":"a","drive":"","owner":"o","profile":"p","client":"c","refresh":"r","pin":"123456789012"}
        """.trimIndent()

        assertNotNull(runCatching { DriveStoredGrant.decode(shortPinJson) }.exceptionOrNull())
        assertNotNull(runCatching { DriveStoredGrant.decode(blankRefreshJson) }.exceptionOrNull())
        assertNotNull(runCatching { DriveStoredGrant.decode(blankDriveJson) }.exceptionOrNull())
    }

    @Test
    fun storedGrantRedactsToString() {
        val grant = DriveStoredGrant(
            actor = "actor-01",
            scope = DriveCinemaScope("drive-01", "owner-01", "profile-01"),
            clientId = "synthetic-oauth-client-id",
            refresh = "secret-refresh-never-printed",
            pin = "987654321098"
        )
        val rendered = grant.toString()
        assertFalse(rendered.contains("secret-refresh-never-printed"))
        assertFalse(rendered.contains("987654321098"))
    }
}
