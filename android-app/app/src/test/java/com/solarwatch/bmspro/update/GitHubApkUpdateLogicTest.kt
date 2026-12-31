package com.solarwatch.bmspro.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class GitHubApkUpdateLogicTest {

    @Test
    fun officialRepoAndHttpsUrlValidation_enforcesRepositoryAndScheme() {
        assertTrue(ReleaseMetadataParser.isOfficialRepoSlug("sameernasir36859-wq/GIGAPOWERBMS"))
        assertFalse(ReleaseMetadataParser.isOfficialRepoSlug("attacker/GIGAPOWERBMS"))
        assertFalse(ReleaseMetadataParser.isOfficialRepoSlug(""))

        assertTrue(
            ReleaseMetadataParser.isAllowedHttpsUrl(
                "https://api.github.com/repos/sameernasir36859-wq/GIGAPOWERBMS/releases/latest"
            )
        )
        assertTrue(
            ReleaseMetadataParser.isAllowedHttpsUrl(
                "https://github.com/sameernasir36859-wq/GIGAPOWERBMS/releases/download/v1.0.2+4/GIGAPOWERBMS.apk"
            )
        )
        assertTrue(
            ReleaseMetadataParser.isAllowedHttpsUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/12345"
            )
        )
        // Reject HTTP, untrusted host, and wrong repo paths.
        assertFalse(
            ReleaseMetadataParser.isAllowedHttpsUrl(
                "http://api.github.com/repos/sameernasir36859-wq/GIGAPOWERBMS/releases/latest"
            )
        )
        assertFalse(
            ReleaseMetadataParser.isAllowedHttpsUrl(
                "https://evil.example.com/GIGAPOWERBMS.apk"
            )
        )
        assertFalse(
            ReleaseMetadataParser.isAllowedHttpsUrl(
                "https://github.com/otheruser/GIGAPOWERBMS/releases/download/v2/GIGAPOWERBMS.apk"
            )
        )
    }

    @Test
    fun productionReleaseGate_rejectsDraftAndPrerelease() {
        assertTrue(ReleaseMetadataParser.isProductionRelease(isDraft = false, isPrerelease = false))
        assertFalse(ReleaseMetadataParser.isProductionRelease(isDraft = true, isPrerelease = false))
        assertFalse(ReleaseMetadataParser.isProductionRelease(isDraft = false, isPrerelease = true))
        assertFalse(ReleaseMetadataParser.isProductionRelease(isDraft = true, isPrerelease = true))
    }

    @Test
    fun versionCodeExtractionAndNumericComparison_preventsDowngradeAndAlphabeticalBugs() {
        val notes = "- **In-App Update Metadata:** `versionCode=12;versionName=1.0.10`"
        assertEquals(12, ReleaseMetadataParser.extractVersionCode("v1.0.10+12", notes))
        assertEquals(7, ReleaseMetadataParser.extractVersionCode("v1.0.9+7", "No body metadata"))
        assertNull(ReleaseMetadataParser.extractVersionCode("v1.0.9", "Missing code"))
        assertEquals("1.0.10", ReleaseMetadataParser.extractVersionName("v1.0.10+12", "Release"))

        assertTrue(ReleaseMetadataParser.isNewerVersionCode(remoteVersionCode = 10, installedVersionCode = 9))
        assertTrue(ReleaseMetadataParser.isNewerVersionCode(remoteVersionCode = 4, installedVersionCode = 3))
        assertFalse(ReleaseMetadataParser.isNewerVersionCode(remoteVersionCode = 3, installedVersionCode = 3))
        assertFalse(ReleaseMetadataParser.isNewerVersionCode(remoteVersionCode = 9, installedVersionCode = 9))
        assertFalse(ReleaseMetadataParser.isNewerVersionCode(remoteVersionCode = 8, installedVersionCode = 9))
        assertFalse(ReleaseMetadataParser.isNewerVersionCode(remoteVersionCode = 0, installedVersionCode = 1))

        // Exact scenario: v1.0.1 (code 3) -> v1.0.1 (code 4)
        val releaseBodyV4 = "- **In-App Update Metadata:** `versionCode=4;versionName=1.0.1;sha256=a904c821c7e980d4c2e0830d6cd63e7db0ae40b4bd453da1b1d623ce30864f28`"
        assertEquals(4, ReleaseMetadataParser.extractVersionCode("v1.0.1+4", releaseBodyV4))
        assertEquals("1.0.1", ReleaseMetadataParser.extractVersionName("v1.0.1+4", "GIGAPOWERBMS v1.0.1 (Build 4)"))

        // Contradictory tag vs body versionCode must be rejected.
        assertNull(ReleaseMetadataParser.extractVersionCode("v1.0.1+5", releaseBodyV4))
    }

    @Test
    fun checksumExtraction_supportsSha256SumsSidecarAndReleaseBody() {
        val expected = "a904c821c7e980d4c2e0830d6cd63e7db0ae40b4bd453da1b1d623ce30864f28"
        val other = "1111111111111111111111111111111111111111111111111111111111111111"

        val multiLineSums = """
            $other  OTHER-FILE.zip
            ${expected.uppercase()}  GIGAPOWERBMS.apk
        """.trimIndent()
        assertEquals(expected, ReleaseMetadataParser.extractSha256ForAsset(multiLineSums))

        // Bare single hash accepted.
        assertEquals(expected, ReleaseMetadataParser.extractSha256ForAsset(expected))

        // Single line referencing a different file is rejected.
        assertNull(ReleaseMetadataParser.extractSha256ForAsset("$other  WRONG.apk"))

        // Release body extraction supports both markdown SHA-256 and inline sha256= metadata.
        val body1 = "- **APK SHA-256:** `$expected`"
        val body2 = "- **In-App Update Metadata:** `versionCode=4;versionName=1.0.2;sha256=$expected`"
        assertEquals(expected, ReleaseMetadataParser.extractSha256FromReleaseBody(body1))
        assertEquals(expected, ReleaseMetadataParser.extractSha256FromReleaseBody(body2))
    }

    @Test
    fun errorMappingAndFormatting_producesClearOperatorMessages() {
        assertTrue(ReleaseMetadataParser.mapNetworkError(UnknownHostException(), "checking").contains("No internet"))
        assertTrue(ReleaseMetadataParser.mapNetworkError(SocketTimeoutException(), "downloading").contains("timed out"))
        assertTrue(ReleaseMetadataParser.mapHttpStatusError(403).contains("403"))
        assertTrue(ReleaseMetadataParser.mapHttpStatusError(404).contains("404"))
        assertTrue(ReleaseMetadataParser.mapHttpStatusError(503).contains("unavailable"))
        assertEquals("GIGAPOWERBMS-v1.0.2_rc1-4.apk", ReleaseMetadataParser.sanitizeApkFileName("1.0.2 rc1", 4))
        assertEquals("6.7 MB", ReleaseMetadataParser.formatBytes((6.7 * 1024 * 1024).toLong()))
    }

    @Test
    fun manifestUrlAndContentTypeValidation_rejectsNonHttpsAndHtmlSpaRewrite() {
        assertTrue(
            UpdateManifestParser.isAllowedManifestUrl(
                "https://gen-lang-client-0588372091.web.app/android-update-manifest.json"
            )
        )
        assertFalse(
            UpdateManifestParser.isAllowedManifestUrl(
                "http://gen-lang-client-0588372091.web.app/android-update-manifest.json"
            )
        )
        assertFalse(
            UpdateManifestParser.isAllowedManifestUrl(
                "https://evil.example.com/android-update-manifest.json"
            )
        )
        assertFalse(
            UpdateManifestParser.isAllowedManifestUrl(
                "https://gen-lang-client-0588372091.web.app/dashboard-manifest.json"
            )
        )

        assertTrue(UpdateManifestParser.isJsonContentType("application/json"))
        assertTrue(UpdateManifestParser.isJsonContentType("application/json; charset=utf-8"))
        assertFalse(UpdateManifestParser.isJsonContentType("text/html; charset=utf-8"))
        assertFalse(UpdateManifestParser.isJsonContentType(""))
        assertFalse(UpdateManifestParser.isJsonContentType(null))
    }

    @Test
    fun parseManifestJson_acceptsValidV1ManifestAndRejectsTamperedFields() {
        val validApkSha = "026a2709876543210123456789abcdef0123456789abcdef0123456789abcdef"
        val validJson = """
            {
              "schemaVersion": 1,
              "packageName": "com.solarwatch.bmspro",
              "versionCode": 6,
              "versionName": "1.1.2",
              "tagName": "v1.1.2+6",
              "releaseTitle": "GIGAPOWERBMS v1.1.2 (Build 6)",
              "releaseNotes": "Line 1\nLine 2 \"quoted\"",
              "publishedAtIso": "2026-12-30T16:00:00Z",
              "apkDownloadUrl": "https://github.com/sameernasir36859-wq/GIGAPOWERBMS/releases/download/v1.1.2%2B6/GIGAPOWERBMS.apk",
              "apkSizeBytes": 7123456,
              "sha256": "$validApkSha",
              "checksumsUrl": "https://github.com/sameernasir36859-wq/GIGAPOWERBMS/releases/download/v1.1.2%2B6/SHA256SUMS.txt",
              "sidecarSha256Url": "https://github.com/sameernasir36859-wq/GIGAPOWERBMS/releases/download/v1.1.2%2B6/GIGAPOWERBMS.apk.sha256",
              "certSha256": "a904c821c7e980d4c2e0830d6cd63e7db0ae40b4bd453da1b1d623ce30864f28",
              "certSha1": "31257d8ed389eba809ee6cdca99f4cdc18d063d8",
              "sourceRepo": "sameernasir36859-wq/GIGAPOWERBMS"
            }
        """.trimIndent()

        val validResult = UpdateManifestParser.parseManifestJson(validJson)
        assertTrue(validResult is ManifestParseResult.Valid)
        val rel = (validResult as ManifestParseResult.Valid).release
        assertEquals(6, rel.versionCode)
        assertEquals("1.1.2", rel.versionName)
        assertEquals(validApkSha, rel.expectedSha256)
        assertEquals(7123456L, rel.apkSizeBytes)
        assertTrue(rel.releaseNotes.contains("Line 2 \"quoted\""))

        // Reject unsupported schemaVersion.
        assertTrue(
            UpdateManifestParser.parseManifestJson(validJson.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"))
                is ManifestParseResult.Invalid
        )
        // Reject invalid packageName.
        assertTrue(
            UpdateManifestParser.parseManifestJson(validJson.replace("com.solarwatch.bmspro", "com.evil.fake"))
                is ManifestParseResult.Invalid
        )
        // Reject untrusted APK download host.
        assertTrue(
            UpdateManifestParser.parseManifestJson(
                validJson.replace("https://github.com/sameernasir36859-wq/GIGAPOWERBMS/releases/download/", "https://evil.example.com/")
            ) is ManifestParseResult.Invalid
        )
        // Reject bad SHA-256 checksum.
        assertTrue(
            UpdateManifestParser.parseManifestJson(validJson.replace(validApkSha, "deadbeef"))
                is ManifestParseResult.Invalid
        )
        // Reject mismatched signing certificate pin.
        assertTrue(
            UpdateManifestParser.parseManifestJson(
                validJson.replace(
                    "a904c821c7e980d4c2e0830d6cd63e7db0ae40b4bd453da1b1d623ce30864f28",
                    "0000000000000000000000000000000000000000000000000000000000000000"
                )
            ) is ManifestParseResult.Invalid
        )
        // Reject HTML SPA rewrite payload.
        assertTrue(
            UpdateManifestParser.parseManifestJson("<!doctype html><html><body>SPA</body></html>")
                is ManifestParseResult.Invalid
        )
    }

    @Test
    fun parseRateLimitResetMs_handlesRetryAfterEpochResetAndDefault() {
        val nowMs = 1_700_000_000_000L
        assertEquals(
            nowMs + 120_000L,
            UpdateManifestParser.parseRateLimitResetMs("120", null, nowMs)
        )
        // Values under 60s are clamped up to 60s to prevent tight retry loops.
        assertEquals(
            nowMs + 60_000L,
            UpdateManifestParser.parseRateLimitResetMs("5", null, nowMs)
        )
        val futureEpochSec = (nowMs / 1000L) + 900L
        assertEquals(
            futureEpochSec * 1000L,
            UpdateManifestParser.parseRateLimitResetMs(null, futureEpochSec.toString(), nowMs)
        )
        // Missing headers fall back to default 15-minute backoff.
        assertEquals(
            nowMs + UpdateManifestParser.DEFAULT_BACKOFF_MS,
            UpdateManifestParser.parseRateLimitResetMs(null, null, nowMs)
        )
        assertEquals("15 min", UpdateManifestParser.formatWaitDuration(15L * 60L * 1000L))
        assertEquals("1 hr 5 min", UpdateManifestParser.formatWaitDuration(65L * 60L * 1000L))
    }
}
