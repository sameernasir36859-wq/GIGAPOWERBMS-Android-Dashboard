package com.solarwatch.bmspro.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SigningCertificateVerifierTest {

    private val officialSha256 = "A904C821C7E980D4C2E0830D6CD63E7DB0AE40B4BD453DA1B1D623CE30864F28"
    private val officialSha1 = "31257D8ED389EBA809EE6CDCA99F4CDC18D063D8"
    private val otherSha256 = "1111111111111111111111111111111111111111111111111111111111111111"
    private val otherSha1 = "2222222222222222222222222222222222222222"

    @Test
    fun fingerprintNormalizationAndFormatting_handlesColonsCaseAndWhitespace() {
        val colonUpper256 = "A9:04:C8:21:C7:E9:80:D4:C2:E0:83:0D:6C:D6:3E:7D:B0:AE:40:B4:BD:45:3D:A1:B1:D6:23:CE:30:86:4F:28"
        val colonUpper1 = "31:25:7D:8E:D3:89:EB:A8:09:EE:6C:DC:A9:9F:4C:DC:18:D0:63:D8"

        assertEquals(
            officialSha256.lowercase(),
            SigningCertificateVerifier.normalizeFingerprint("  $colonUpper256 \n")
        )
        assertEquals(
            officialSha1.lowercase(),
            SigningCertificateVerifier.normalizeFingerprint(colonUpper1)
        )
        assertEquals(colonUpper256, SigningCertificateVerifier.formatFingerprint(officialSha256))
        assertEquals(colonUpper1, SigningCertificateVerifier.formatFingerprint(officialSha1))
    }

    @Test
    fun digestCertificateDer_computesExactSha256AndSha1() {
        val sample = "GIGAPOWERBMS-cert-vector".toByteArray(Charsets.UTF_8)
        val digest = SigningCertificateVerifier.digestCertificateDer(sample)
        assertEquals(64, digest.sha256Hex.length)
        assertEquals(40, digest.sha1Hex.length)
        assertEquals(SigningCertificateVerifier.sha256Hex(sample), digest.sha256Hex)
        assertEquals(SigningCertificateVerifier.sha1Hex(sample), digest.sha1Hex)
    }

    @Test
    fun verifySignerDigests_acceptsMatchingOfficialCertificateRegardlessOfFormatting() {
        val officialUpperColon = CertificateDigest(
            sha256Hex = "A9:04:C8:21:C7:E9:80:D4:C2:E0:83:0D:6C:D6:3E:7D:B0:AE:40:B4:BD:45:3D:A1:B1:D6:23:CE:30:86:4F:28",
            sha1Hex = "31:25:7D:8E:D3:89:EB:A8:09:EE:6C:DC:A9:9F:4C:DC:18:D0:63:D8"
        )
        val officialLowerRaw = CertificateDigest(
            sha256Hex = officialSha256.lowercase(),
            sha1Hex = officialSha1.lowercase()
        )

        val result = SigningCertificateVerifier.verifySignerDigests(
            installedDigests = setOf(officialUpperColon),
            archiveDigests = setOf(officialLowerRaw)
        )
        assertNull(result)
    }

    @Test
    fun verifySignerDigests_rejectsMismatchingArchiveAndInstalledCertificates() {
        val official = CertificateDigest(officialSha256, officialSha1)
        val wrong = CertificateDigest(otherSha256, otherSha1)

        // Archive signed with a different key.
        val archiveMismatch = SigningCertificateVerifier.verifySignerDigests(
            installedDigests = setOf(official),
            archiveDigests = setOf(wrong)
        )
        assertNotNull(archiveMismatch)
        assertTrue(archiveMismatch!!.contains("ARCHIVE_SHA256_AND_SHA1_MISMATCH"))
        assertTrue(archiveMismatch.contains("Pinned SHA-256:"))

        // Installed app signed with a different key (even if archive matches pinned).
        val installedMismatch = SigningCertificateVerifier.verifySignerDigests(
            installedDigests = setOf(wrong),
            archiveDigests = setOf(official)
        )
        assertNotNull(installedMismatch)
        assertTrue(installedMismatch!!.contains("INSTALLED_NOT_MATCHING_ARCHIVE"))
        assertTrue(installedMismatch.contains("debug-signed validation build"))

        // Matching SHA-256 but mismatched SHA-1 must still be rejected.
        val sha1Mismatch = SigningCertificateVerifier.verifySignerDigests(
            installedDigests = setOf(official),
            archiveDigests = setOf(CertificateDigest(officialSha256, otherSha1))
        )
        assertNotNull(sha1Mismatch)
        assertTrue(sha1Mismatch!!.contains("ARCHIVE_SHA1_MISMATCH"))
    }

    @Test
    fun verifySignerDigests_failsClosedWhenCertificatesAreMissing() {
        val official = CertificateDigest(officialSha256, officialSha1)

        val missingArchive = SigningCertificateVerifier.verifySignerDigests(
            installedDigests = setOf(official),
            archiveDigests = emptySet()
        )
        assertNotNull(missingArchive)
        assertTrue(missingArchive!!.contains("ARCHIVE_CERT_MISSING"))

        val missingInstalled = SigningCertificateVerifier.verifySignerDigests(
            installedDigests = emptySet(),
            archiveDigests = setOf(official)
        )
        assertNotNull(missingInstalled)
        assertTrue(missingInstalled!!.contains("INSTALLED_CERT_MISSING"))
    }

    @Test
    fun verifySignerDigestsDetailed_reportsExtractionSourceAndFallbackResult() {
        val official = CertificateDigest(officialSha256, officialSha1)
        val report = SigningCertificateVerifier.verifySignerDigestsDetailed(
            installedTrace = CertExtractionTrace(
                label = "Installed",
                digests = setOf(official),
                pmQuerySucceeded = true,
                sourceMethod = "GET_SIGNING_CERTIFICATES:signingCertificateHistory",
                hasMultipleSigners = false
            ),
            archiveTrace = CertExtractionTrace(
                label = "Archive",
                digests = emptySet(),
                pmQuerySucceeded = false,
                sourceMethod = "none",
                hasMultipleSigners = null,
                v2v3FallbackAttempted = true,
                v2v3FallbackResult = "no_apk_sig_block_magic"
            )
        )
        assertEquals("ARCHIVE_CERT_MISSING", report.failureStage)
        assertTrue(report.userMessage!!.contains("GET_SIGNING_CERTIFICATES:signingCertificateHistory"))
        assertTrue(report.userMessage!!.contains("v2v3Tried=true"))
        assertTrue(report.userMessage!!.contains("no_apk_sig_block_magic"))
    }

    @Test
    fun formatDiagnosticReport_rendersFullSafeTraceForPassAndFail() {
        val official = CertificateDigest(officialSha256, officialSha1)
        val passReport = SigningCertificateVerifier.verifySignerDigestsDetailed(
            installedTrace = CertExtractionTrace(
                label = "Installed",
                digests = setOf(official),
                pmQuerySucceeded = true,
                sourceMethod = "GET_SIGNING_CERTIFICATES:apkContentsSigners",
                hasMultipleSigners = false
            ),
            archiveTrace = CertExtractionTrace(
                label = "Archive",
                digests = setOf(official),
                pmQuerySucceeded = true,
                sourceMethod = "v2v3Fallback:v2",
                hasMultipleSigners = null,
                v2v3FallbackAttempted = true,
                v2v3FallbackResult = "verified(v2,certs=1)"
            )
        )
        assertTrue(passReport.isValid)
        val formatted = SigningCertificateVerifier.formatDiagnosticReport(passReport)
        assertTrue(formatted.contains("Cert Check: PASS"))
        assertTrue(formatted.contains("Pinned SHA-256: A9:04:C8:"))
        assertTrue(formatted.contains("Pinned SHA-1: 31:25:7D:"))
        assertTrue(formatted.contains("GET_SIGNING_CERTIFICATES:apkContentsSigners"))
        assertTrue(formatted.contains("v2v3Fallback:v2"))
        assertTrue(formatted.contains("verified(v2,certs=1)"))
    }

    @Test
    fun extractVerifiedSignerCertsFromApk_rejectsNonApkAndUnsignedFiles() {
        val temp = File.createTempFile("unsigned-test", ".apk")
        try {
            temp.writeBytes("not a valid apk archive".toByteArray(Charsets.UTF_8))
            val detailed = SigningCertificateVerifier.extractVerifiedSignerCertsFromApkDetailed(temp)
            assertTrue(detailed.certs.isEmpty())
            assertEquals("no_zip_eocd", detailed.detail)
        } finally {
            temp.delete()
        }
    }
}
