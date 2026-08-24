package com.thomrnowtea.livetracks.data

import com.thomrnowtea.livetracks.domain.AppReleaseMetadata
import com.thomrnowtea.livetracks.domain.UpdateFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubAppReleaseRepositoryTest {
    @Test
    fun `invalid newest candidate does not block the next valid release`() {
        val selected = selectLatestValidRelease(sequenceOf(
            {
                throw UpdateRepositoryException(
                    UpdateFailure.INVALID_METADATA,
                    "newest metadata is invalid",
                )
            },
            { release(versionCode = 19) },
        ))

        assertEquals(19L, selected?.versionCode)
    }

    @Test
    fun `inverted API order still selects the highest version code`() {
        val selected = selectLatestValidRelease(sequenceOf(
            { release(versionCode = 10) },
            { release(versionCode = 20) },
        ))

        assertEquals(20L, selected?.versionCode)
    }

    @Test
    fun `network failures remain primary and are not hidden by later candidates`() {
        val error = assertThrows(UpdateRepositoryException::class.java) {
            selectLatestValidRelease(sequenceOf(
                {
                    throw UpdateRepositoryException(
                        UpdateFailure.NETWORK,
                        "metadata request failed",
                    )
                },
                { release(versionCode = 20) },
            ))
        }

        assertEquals(UpdateFailure.NETWORK, error.failure)
    }

    private fun release(versionCode: Long) = AppReleaseMetadata(
        schemaVersion = GitHubAppReleaseRepository.SUPPORTED_SCHEMA,
        version = "0.2.0",
        versionCode = versionCode,
        tag = "v0.2.0",
        apkUrl = "https://github.com/thomrnowtea/livetracks/releases/download/v0.2.0/LiveTracks.apk",
        sha256 = "0".repeat(64),
        packageName = GitHubAppReleaseRepository.EXPECTED_PACKAGE,
        releaseUrl = "https://github.com/thomrnowtea/livetracks/releases/tag/v0.2.0",
        prerelease = false,
    )
}
