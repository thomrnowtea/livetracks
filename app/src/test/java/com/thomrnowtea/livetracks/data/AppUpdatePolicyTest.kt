package com.thomrnowtea.livetracks.data

import com.thomrnowtea.livetracks.domain.AppReleaseMetadata
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatePolicyTest {
    @Test
    fun `release with a higher version code is offered`() {
        assertTrue(isNewerRelease(41, release(versionCode = 42)))
    }

    @Test
    fun `same or older version code is never offered`() {
        assertFalse(isNewerRelease(42, release(versionCode = 42)))
        assertFalse(isNewerRelease(43, release(versionCode = 42)))
    }

    @Test
    fun `release metadata accepts only immutable exact repository assets`() {
        requireTrustedReleaseMetadata(release(versionCode = 42))

        assertThrows(UpdateRepositoryException::class.java) {
            requireTrustedReleaseMetadata(release(
                versionCode = 42,
                apkUrl = "https://github.com/thomrnowtea/livetracks/releases/download/v0.1.0-alpha.1/other.apk",
            ))
        }
        assertThrows(UpdateRepositoryException::class.java) {
            requireTrustedReleaseMetadata(release(
                versionCode = 42,
                releaseUrl = "https://github.com/thomrnowtea/livetracks/releases/tag/v0.1.0-alpha.1?redirect=1",
            ))
        }
    }

    @Test
    fun `single signer rotation requires the installed signer in the archive lineage`() {
        val original = byteArrayOf(1)
        val rotated = byteArrayOf(2)
        val divergent = byteArrayOf(3)

        assertTrue(signerLineageAllowsUpgrade(
            installedCurrent = listOf(original),
            installedHasMultipleSigners = false,
            archiveCurrent = listOf(rotated),
            archiveHistory = listOf(original, rotated),
            archiveHasMultipleSigners = false,
        ))
        assertFalse(signerLineageAllowsUpgrade(
            installedCurrent = listOf(rotated),
            installedHasMultipleSigners = false,
            archiveCurrent = listOf(divergent),
            archiveHistory = listOf(original, divergent),
            archiveHasMultipleSigners = false,
        ))
    }

    @Test
    fun `multiple signer updates require the exact current signer set`() {
        val first = byteArrayOf(1)
        val second = byteArrayOf(2)

        assertTrue(signerLineageAllowsUpgrade(
            installedCurrent = listOf(first, second),
            installedHasMultipleSigners = true,
            archiveCurrent = listOf(second, first),
            archiveHistory = emptyList(),
            archiveHasMultipleSigners = true,
        ))
        assertFalse(signerLineageAllowsUpgrade(
            installedCurrent = listOf(first, second),
            installedHasMultipleSigners = true,
            archiveCurrent = listOf(first),
            archiveHistory = emptyList(),
            archiveHasMultipleSigners = true,
        ))
    }

    private fun release(
        versionCode: Long,
        apkUrl: String = "https://github.com/thomrnowtea/livetracks/releases/download/v0.1.0-alpha.1/LiveTracks.apk",
        releaseUrl: String = "https://github.com/thomrnowtea/livetracks/releases/tag/v0.1.0-alpha.1",
    ) = AppReleaseMetadata(
        schemaVersion = 1,
        version = "0.1.0-alpha.1",
        versionCode = versionCode,
        tag = "v0.1.0-alpha.1",
        apkUrl = apkUrl,
        sha256 = "0".repeat(64),
        packageName = "com.thomrnowtea.livetracks",
        releaseUrl = releaseUrl,
        prerelease = true,
    )
}
