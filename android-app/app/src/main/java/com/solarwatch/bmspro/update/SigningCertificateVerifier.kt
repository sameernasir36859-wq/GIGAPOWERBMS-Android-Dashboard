package com.solarwatch.bmspro.update

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.util.Locale

data class CertificateDigest(
    val sha256Hex: String,
    val sha1Hex: String
)

data class ApkBlockVerificationResult(
    val certs: List<ByteArray>,
    val schemeUsed: String,
    val detail: String
)

data class CertExtractionTrace(
    val label: String,
    val digests: Set<CertificateDigest>,
    val pmQuerySucceeded: Boolean,
    val sourceMethod: String,
    val hasMultipleSigners: Boolean? = null,
    val v2v3FallbackAttempted: Boolean = false,
    val v2v3FallbackResult: String = "not_attempted"
)

data class CertVerificationReport(
    val isValid: Boolean,
    val failureStage: String?,
    val installedTrace: CertExtractionTrace,
    val archiveTrace: CertExtractionTrace,
    val pinnedSha256: String,
    val pinnedSha1: String,
    val userMessage: String?
)

/**
 * Pure-JVM signing-certificate verification and cryptographic APK Signature Scheme v2/v3 verifier.
 *
 * Zero Android dependencies so fingerprint normalization, certificate comparison, diagnostic
 * reporting, and APK Signature Block verification are directly unit-testable on the JVM.
 */
object SigningCertificateVerifier {
    // Public fingerprints of the original GIGAPOWERBMS release signing certificate (never secrets).
    const val TRUSTED_ORIGINAL_CERT_SHA256 =
        "A904C821C7E980D4C2E0830D6CD63E7DB0AE40B4BD453DA1B1D623CE30864F28"
    const val TRUSTED_ORIGINAL_CERT_SHA1 =
        "31257D8ED389EBA809EE6CDCA99F4CDC18D063D8"

    private const val ZIP_EOCD_SIGNATURE = 0x06054B50L
    private const val ZIP_EOCD_MIN_SIZE = 22
    private const val ZIP_EOCD_MAX_COMMENT_SIZE = 65535
    private const val ZIP_EOCD_CENTRAL_DIR_OFFSET_POS = 16
    private const val ZIP_ZIP64_SENTINEL = 0xFFFFFFFFL

    private const val APK_SIG_BLOCK_MIN_SIZE = 32L
    private val APK_SIG_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
    private const val APK_SIGNATURE_SCHEME_V2_BLOCK_ID = 0x7109871AL
    private const val APK_SIGNATURE_SCHEME_V3_BLOCK_ID = 0xF05368C0L

    private const val CONTENT_DIGEST_CHUNK_SIZE = 1024 * 1024
    private const val CHUNK_PREFIX_BYTE: Byte = 0xA5.toByte()
    private const val TOP_LEVEL_PREFIX_BYTE: Byte = 0x5A.toByte()

    private const val SIG_RSA_PSS_SHA256 = 0x0101L
    private const val SIG_RSA_PSS_SHA512 = 0x0102L
    private const val SIG_RSA_PKCS1_SHA256 = 0x0103L
    private const val SIG_RSA_PKCS1_SHA512 = 0x0104L
    private const val SIG_ECDSA_SHA256 = 0x0201L
    private const val SIG_ECDSA_SHA512 = 0x0202L

    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val SHA1_REGEX = Regex("^[0-9a-f]{40}$")

    fun normalizeFingerprint(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.replace(":", "")
            .replace(Regex("\\s+"), "")
            .lowercase(Locale.US)
    }

    fun formatFingerprint(raw: String): String {
        val norm = normalizeFingerprint(raw).uppercase(Locale.US)
        if (norm.isEmpty()) return ""
        return norm.chunked(2).joinToString(":")
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    fun digestCertificateDer(certDerBytes: ByteArray): CertificateDigest {
        return CertificateDigest(
            sha256Hex = sha256Hex(certDerBytes),
            sha1Hex = sha1Hex(certDerBytes)
        )
    }

    private fun formatDigestSet(digests: Set<CertificateDigest>): String {
        if (digests.isEmpty()) return "NONE"
        return digests.joinToString("; ") {
            "SHA-256=${formatFingerprint(it.sha256Hex)}, SHA-1=${formatFingerprint(it.sha1Hex)}"
        }
    }

    private fun formatTraceSummary(trace: CertExtractionTrace): String {
        val multi = trace.hasMultipleSigners?.toString() ?: "n/a"
        return "${trace.label}: pmOk=${trace.pmQuerySucceeded}, source=${trace.sourceMethod}, " +
            "multiSigner=$multi, v2v3Tried=${trace.v2v3FallbackAttempted}, " +
            "v2v3Result=${trace.v2v3FallbackResult}, certs=[${formatDigestSet(trace.digests)}]"
    }

    /**
     * Formats a complete, safe (public fingerprints and stage statuses only) diagnostic summary
     * for both passing and failing [CertVerificationReport] results.
     */
    fun formatDiagnosticReport(report: CertVerificationReport): String = buildString {
        append("Cert Check: ").append(if (report.isValid) "PASS" else "FAIL")
        if (!report.failureStage.isNullOrBlank()) {
            append(" (Stage: ").append(report.failureStage).append(")")
        }
        append("\nPinned SHA-256: ").append(report.pinnedSha256.ifEmpty { "INVALID" })
        append("\nPinned SHA-1: ").append(report.pinnedSha1.ifEmpty { "INVALID" })
        append("\n").append(formatTraceSummary(report.installedTrace))
        append("\n").append(formatTraceSummary(report.archiveTrace))
    }

    /**
     * Evaluates extracted installed and archive signing certificates against BOTH the pinned
     * original GIGAPOWERBMS fingerprints and each other, returning a safe diagnostic report
     * (public fingerprints and stage statuses only — never private keys, tokens, or user data).
     */
    fun verifySignerDigestsDetailed(
        installedTrace: CertExtractionTrace,
        archiveTrace: CertExtractionTrace,
        expectedSha256: String = TRUSTED_ORIGINAL_CERT_SHA256,
        expectedSha1: String = TRUSTED_ORIGINAL_CERT_SHA1
    ): CertVerificationReport {
        val normExpected256 = normalizeFingerprint(expectedSha256)
        val normExpected1 = normalizeFingerprint(expectedSha1)
        val pinned256Fmt = formatFingerprint(normExpected256)
        val pinned1Fmt = formatFingerprint(normExpected1)

        fun fail(stage: String, reason: String, hint: String? = null): CertVerificationReport {
            val diag = buildString {
                append(reason)
                if (!hint.isNullOrBlank()) {
                    append("\n").append(hint)
                }
                append("\nStage: ").append(stage)
                append("\nPinned SHA-256: ").append(pinned256Fmt.ifEmpty { "INVALID" })
                append("\nPinned SHA-1: ").append(pinned1Fmt.ifEmpty { "INVALID" })
                append("\n").append(formatTraceSummary(installedTrace))
                append("\n").append(formatTraceSummary(archiveTrace))
            }
            return CertVerificationReport(
                isValid = false,
                failureStage = stage,
                installedTrace = installedTrace,
                archiveTrace = archiveTrace,
                pinnedSha256 = pinned256Fmt,
                pinnedSha1 = pinned1Fmt,
                userMessage = diag
            )
        }

        if (archiveTrace.digests.isEmpty()) {
            return fail(
                stage = "ARCHIVE_CERT_MISSING",
                reason = "Downloaded APK signing certificate could not be extracted."
            )
        }
        if (installedTrace.digests.isEmpty()) {
            return fail(
                stage = "INSTALLED_CERT_MISSING",
                reason = "Installed app signing certificate could not be extracted."
            )
        }
        if (!SHA256_REGEX.matches(normExpected256) || !SHA1_REGEX.matches(normExpected1)) {
            return fail(
                stage = "PINNED_CONFIG_INVALID",
                reason = "Trusted certificate fingerprint configuration is invalid."
            )
        }

        val normalizedArchive = archiveTrace.digests.map {
            CertificateDigest(normalizeFingerprint(it.sha256Hex), normalizeFingerprint(it.sha1Hex))
        }.toSet()
        val normalizedInstalled = installedTrace.digests.map {
            CertificateDigest(normalizeFingerprint(it.sha256Hex), normalizeFingerprint(it.sha1Hex))
        }.toSet()

        val archiveSha256Matches = normalizedArchive.any { it.sha256Hex == normExpected256 }
        val archiveSha1Matches = normalizedArchive.any { it.sha1Hex == normExpected1 }
        val trustedArchiveMatches = normalizedArchive.filter {
            it.sha256Hex == normExpected256 && it.sha1Hex == normExpected1
        }.toSet()

        if (trustedArchiveMatches.isEmpty()) {
            val stage = when {
                !archiveSha256Matches && !archiveSha1Matches -> "ARCHIVE_SHA256_AND_SHA1_MISMATCH"
                !archiveSha256Matches -> "ARCHIVE_SHA256_MISMATCH"
                else -> "ARCHIVE_SHA1_MISMATCH"
            }
            return fail(
                stage = stage,
                reason = "Incompatible APK signing certificate: downloaded APK does not match the pinned GIGAPOWERBMS release certificate."
            )
        }

        val installedMatchesPinned = normalizedInstalled.any {
            it.sha256Hex == normExpected256 && it.sha1Hex == normExpected1
        }
        if (normalizedInstalled.intersect(trustedArchiveMatches).isEmpty()) {
            val hint = if (!installedMatchesPinned) {
                "Note: The installed app does NOT match the pinned original release certificate (it may be a debug-signed validation build)."
            } else {
                null
            }
            return fail(
                stage = "INSTALLED_NOT_MATCHING_ARCHIVE",
                reason = "Incompatible signing certificate: downloaded APK does not match the installed app certificate.",
                hint = hint
            )
        }

        return CertVerificationReport(
            isValid = true,
            failureStage = null,
            installedTrace = installedTrace,
            archiveTrace = archiveTrace,
            pinnedSha256 = pinned256Fmt,
            pinnedSha1 = pinned1Fmt,
            userMessage = null
        )
    }

    /**
     * Strict convenience wrapper used by callers and unit tests.
     * Returns null when valid, or an explicit diagnostic error message when verification fails.
     */
    fun verifySignerDigests(
        installedDigests: Set<CertificateDigest>,
        archiveDigests: Set<CertificateDigest>,
        expectedSha256: String = TRUSTED_ORIGINAL_CERT_SHA256,
        expectedSha1: String = TRUSTED_ORIGINAL_CERT_SHA1
    ): String? {
        return verifySignerDigestsDetailed(
            installedTrace = CertExtractionTrace(
                label = "Installed",
                digests = installedDigests,
                pmQuerySucceeded = installedDigests.isNotEmpty(),
                sourceMethod = if (installedDigests.isNotEmpty()) "direct" else "none"
            ),
            archiveTrace = CertExtractionTrace(
                label = "Archive",
                digests = archiveDigests,
                pmQuerySucceeded = archiveDigests.isNotEmpty(),
                sourceMethod = if (archiveDigests.isNotEmpty()) "direct" else "none"
            ),
            expectedSha256 = expectedSha256,
            expectedSha1 = expectedSha1
        ).userMessage
    }

    /**
     * Cryptographically verifies an APK Signature Scheme v3 (preferred) or v2 block inside [apkFile]
     * with full stage diagnostics (never returning unverified certificates).
     */
    fun extractVerifiedSignerCertsFromApkDetailed(
        apkFile: File,
        runtimeSdkInt: Int? = null
    ): ApkBlockVerificationResult {
        if (!apkFile.exists() || !apkFile.isFile || !apkFile.canRead()) {
            return ApkBlockVerificationResult(emptyList(), "none", "file_unreadable")
        }
        return try {
            RandomAccessFile(apkFile, "r").use { raf ->
                val fileSize = raf.length()
                val eocdOffset = findEocdOffset(raf, fileSize)
                    ?: return ApkBlockVerificationResult(emptyList(), "none", "no_zip_eocd")
                val centralDirOffset = readUint32Le(raf, eocdOffset + ZIP_EOCD_CENTRAL_DIR_OFFSET_POS)
                if (centralDirOffset == ZIP_ZIP64_SENTINEL) {
                    return ApkBlockVerificationResult(emptyList(), "none", "zip64_unsupported")
                }
                if (centralDirOffset < APK_SIG_BLOCK_MIN_SIZE || centralDirOffset > eocdOffset) {
                    return ApkBlockVerificationResult(emptyList(), "none", "invalid_cd_offset")
                }

                val magic = ByteArray(APK_SIG_BLOCK_MAGIC.size)
                raf.seek(centralDirOffset - APK_SIG_BLOCK_MAGIC.size)
                raf.readFully(magic)
                if (!magic.contentEquals(APK_SIG_BLOCK_MAGIC)) {
                    return ApkBlockVerificationResult(emptyList(), "none", "no_apk_sig_block_magic")
                }

                val blockSizeFooter = readUint64Le(raf, centralDirOffset - 24L)
                if (blockSizeFooter < 24L || blockSizeFooter > centralDirOffset - 8L) {
                    return ApkBlockVerificationResult(emptyList(), "none", "invalid_sig_block_footer")
                }

                val sigBlockStart = centralDirOffset - 8L - blockSizeFooter
                val blockSizeHeader = readUint64Le(raf, sigBlockStart)
                if (blockSizeHeader != blockSizeFooter) {
                    return ApkBlockVerificationResult(emptyList(), "none", "sig_block_size_mismatch")
                }

                val pairsEnd = centralDirOffset - 24L
                var v2Block: ByteArray? = null
                var v3Block: ByteArray? = null
                var pos = sigBlockStart + 8L

                while (pos < pairsEnd) {
                    if (pairsEnd - pos < 12L) {
                        return ApkBlockVerificationResult(emptyList(), "none", "truncated_sig_pair")
                    }
                    val pairLen = readUint64Le(raf, pos)
                    if (pairLen < 4L || pairLen > pairsEnd - (pos + 8L)) {
                        return ApkBlockVerificationResult(emptyList(), "none", "invalid_sig_pair_len")
                    }
                    val pairId = readUint32Le(raf, pos + 8L)
                    val valueLenLong = pairLen - 4L
                    if (valueLenLong > Int.MAX_VALUE.toLong()) {
                        return ApkBlockVerificationResult(emptyList(), "none", "sig_pair_too_large")
                    }
                    val valueStart = pos + 12L
                    if (pairId == APK_SIGNATURE_SCHEME_V3_BLOCK_ID && v3Block == null) {
                        val buf = ByteArray(valueLenLong.toInt())
                        raf.seek(valueStart)
                        raf.readFully(buf)
                        v3Block = buf
                    } else if (pairId == APK_SIGNATURE_SCHEME_V2_BLOCK_ID && v2Block == null) {
                        val buf = ByteArray(valueLenLong.toInt())
                        raf.seek(valueStart)
                        raf.readFully(buf)
                        v2Block = buf
                    }
                    pos = valueStart + valueLenLong
                }

                if (v3Block == null && v2Block == null) {
                    return ApkBlockVerificationResult(emptyList(), "none", "no_v2_or_v3_block")
                }

                val digestCache = mutableMapOf<String, ByteArray>()
                var v3Detail = "absent"
                if (v3Block != null) {
                    val v3Res = verifySchemeBlock(
                        raf = raf,
                        fileSize = fileSize,
                        sigBlockStart = sigBlockStart,
                        centralDirOffset = centralDirOffset,
                        eocdOffset = eocdOffset,
                        blockBytes = v3Block,
                        isV3 = true,
                        runtimeSdkInt = runtimeSdkInt,
                        digestCache = digestCache
                    )
                    if (v3Res.certs.isNotEmpty()) return v3Res
                    v3Detail = v3Res.detail
                }
                if (v2Block != null) {
                    val v2Res = verifySchemeBlock(
                        raf = raf,
                        fileSize = fileSize,
                        sigBlockStart = sigBlockStart,
                        centralDirOffset = centralDirOffset,
                        eocdOffset = eocdOffset,
                        blockBytes = v2Block,
                        isV3 = false,
                        runtimeSdkInt = runtimeSdkInt,
                        digestCache = digestCache
                    )
                    if (v2Res.certs.isNotEmpty()) return v2Res
                    return ApkBlockVerificationResult(
                        certs = emptyList(),
                        schemeUsed = "none",
                        detail = "v3=$v3Detail, v2=${v2Res.detail}"
                    )
                }
                ApkBlockVerificationResult(emptyList(), "none", "v3=$v3Detail, v2=absent")
            }
        } catch (t: Throwable) {
            ApkBlockVerificationResult(emptyList(), "none", "exception:${t.javaClass.simpleName}")
        }
    }

    fun extractVerifiedSignerCertsFromApk(
        apkFile: File,
        runtimeSdkInt: Int? = null
    ): List<ByteArray> = extractVerifiedSignerCertsFromApkDetailed(apkFile, runtimeSdkInt).certs

    private fun verifySchemeBlock(
        raf: RandomAccessFile,
        fileSize: Long,
        sigBlockStart: Long,
        centralDirOffset: Long,
        eocdOffset: Long,
        blockBytes: ByteArray,
        isV3: Boolean,
        runtimeSdkInt: Int?,
        digestCache: MutableMap<String, ByteArray>
    ): ApkBlockVerificationResult {
        val scheme = if (isV3) "v3" else "v2"
        val root = ByteBuffer.wrap(blockBytes).order(ByteOrder.LITTLE_ENDIAN)
        val signersBuf = readLengthPrefixedSlice(root)
            ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_signers_seq")
        val verifiedCerts = mutableListOf<ByteArray>()
        val certFactory = CertificateFactory.getInstance("X.509")
        var lastReason = "no_matching_signer"

        while (signersBuf.hasRemaining()) {
            val signerBuf = readLengthPrefixedSlice(signersBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_signer_entry")
            val signedDataBytes = readLengthPrefixedBytes(signerBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_signed_data")
            if (isV3) {
                if (signerBuf.remaining() < 8) {
                    return ApkBlockVerificationResult(emptyList(), scheme, "bad_v3_sdk_range")
                }
                val minSdk = signerBuf.int
                val maxSdk = signerBuf.int
                if (runtimeSdkInt != null && (runtimeSdkInt < minSdk || runtimeSdkInt > maxSdk)) {
                    lastReason = "sdk_range_skip($runtimeSdkInt not in $minSdk..$maxSdk)"
                    continue
                }
            }
            val signaturesBuf = readLengthPrefixedSlice(signerBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_signatures_seq")
            val publicKeyBytes = readLengthPrefixedBytes(signerBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_public_key")

            val signedDataBuf = ByteBuffer.wrap(signedDataBytes).order(ByteOrder.LITTLE_ENDIAN)
            val digestsBuf = readLengthPrefixedSlice(signedDataBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_digests_seq")
            val certsBuf = readLengthPrefixedSlice(signedDataBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_certs_seq")
            val leafCertBytes = readLengthPrefixedBytes(certsBuf)
                ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_leaf_cert")

            val x509 = runCatching {
                certFactory.generateCertificate(leafCertBytes.inputStream()) as X509Certificate
            }.getOrNull() ?: return ApkBlockVerificationResult(emptyList(), scheme, "invalid_x509")

            if (!x509.publicKey.encoded.contentEquals(publicKeyBytes)) {
                return ApkBlockVerificationResult(emptyList(), scheme, "pubkey_mismatch")
            }

            val digestByAlgId = mutableMapOf<Long, ByteArray>()
            while (digestsBuf.hasRemaining()) {
                val entry = readLengthPrefixedSlice(digestsBuf)
                    ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_digest_entry")
                if (entry.remaining() < 4) {
                    return ApkBlockVerificationResult(emptyList(), scheme, "truncated_digest_alg")
                }
                val algId = entry.int.toLong() and 0xFFFFFFFFL
                val digestBytes = readLengthPrefixedBytes(entry)
                    ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_digest_bytes")
                digestByAlgId[algId] = digestBytes
            }

            var signerVerified = false
            var signerReason = "no_supported_sig_alg"
            while (signaturesBuf.hasRemaining()) {
                val entry = readLengthPrefixedSlice(signaturesBuf)
                    ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_sig_entry")
                if (entry.remaining() < 4) {
                    return ApkBlockVerificationResult(emptyList(), scheme, "truncated_sig_alg")
                }
                val algId = entry.int.toLong() and 0xFFFFFFFFL
                val sigBytes = readLengthPrefixedBytes(entry)
                    ?: return ApkBlockVerificationResult(emptyList(), scheme, "bad_sig_bytes")
                val spec = signatureAlgorithmSpec(algId)
                if (spec == null) {
                    signerReason = "unsupported_alg(0x${algId.toString(16)})"
                    continue
                }
                val expectedDigest = digestByAlgId[algId]
                if (expectedDigest == null) {
                    signerReason = "missing_digest(0x${algId.toString(16)})"
                    continue
                }

                val sigAttempt = runCatching {
                    val sig = Signature.getInstance(spec.jcaSignatureName)
                    if (spec.pssParams != null) {
                        sig.setParameter(spec.pssParams)
                    }
                    sig.initVerify(x509.publicKey)
                    sig.update(signedDataBytes)
                    sig.verify(sigBytes)
                }
                if (sigAttempt.isFailure) {
                    signerReason = "jca_error(${sigAttempt.exceptionOrNull()?.javaClass?.simpleName})"
                    continue
                }
                if (sigAttempt.getOrDefault(false) != true) {
                    signerReason = "sig_verify_false(0x${algId.toString(16)})"
                    continue
                }

                val actualDigest = digestCache.getOrPut(spec.digestAlgorithm) {
                    computeChunkedApkDigest(
                        raf = raf,
                        fileSize = fileSize,
                        sigBlockStart = sigBlockStart,
                        centralDirOffset = centralDirOffset,
                        eocdOffset = eocdOffset,
                        digestAlgorithm = spec.digestAlgorithm
                    )
                }
                if (MessageDigest.isEqual(actualDigest, expectedDigest)) {
                    signerVerified = true
                    break
                } else {
                    signerReason = "digest_mismatch(0x${algId.toString(16)})"
                }
            }

            if (signerVerified) {
                verifiedCerts.add(leafCertBytes)
            } else {
                // Fail closed if any signer for this SDK range fails verification.
                return ApkBlockVerificationResult(emptyList(), scheme, signerReason)
            }
        }
        return if (verifiedCerts.isNotEmpty()) {
            ApkBlockVerificationResult(verifiedCerts, scheme, "verified($scheme,certs=${verifiedCerts.size})")
        } else {
            ApkBlockVerificationResult(emptyList(), scheme, lastReason)
        }
    }

    private data class SigAlgSpec(
        val jcaSignatureName: String,
        val digestAlgorithm: String,
        val pssParams: PSSParameterSpec? = null
    )

    private fun signatureAlgorithmSpec(algId: Long): SigAlgSpec? = when (algId) {
        SIG_RSA_PSS_SHA256 -> SigAlgSpec(
            jcaSignatureName = "SHA256withRSA/PSS",
            digestAlgorithm = "SHA-256",
            pssParams = PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1)
        )
        SIG_RSA_PSS_SHA512 -> SigAlgSpec(
            jcaSignatureName = "SHA512withRSA/PSS",
            digestAlgorithm = "SHA-512",
            pssParams = PSSParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1)
        )
        SIG_RSA_PKCS1_SHA256 -> SigAlgSpec("SHA256withRSA", "SHA-256")
        SIG_RSA_PKCS1_SHA512 -> SigAlgSpec("SHA512withRSA", "SHA-512")
        SIG_ECDSA_SHA256 -> SigAlgSpec("SHA256withECDSA", "SHA-256")
        SIG_ECDSA_SHA512 -> SigAlgSpec("SHA512withECDSA", "SHA-512")
        else -> null
    }

    private fun computeChunkedApkDigest(
        raf: RandomAccessFile,
        fileSize: Long,
        sigBlockStart: Long,
        centralDirOffset: Long,
        eocdOffset: Long,
        digestAlgorithm: String
    ): ByteArray {
        val eocdSizeLong = fileSize - eocdOffset
        require(eocdSizeLong in ZIP_EOCD_MIN_SIZE.toLong()..Int.MAX_VALUE.toLong()) {
            "Invalid EOCD size"
        }
        val eocdBytes = ByteArray(eocdSizeLong.toInt())
        raf.seek(eocdOffset)
        raf.readFully(eocdBytes)
        // Per APK Signature Scheme v2/v3 spec, patch EOCD central-dir offset to sigBlockStart.
        val patchedOffset = ByteBuffer.wrap(eocdBytes, ZIP_EOCD_CENTRAL_DIR_OFFSET_POS, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        patchedOffset.putInt(sigBlockStart.toInt())

        val chunkDigests = mutableListOf<ByteArray>()
        val ioBuffer = ByteArray(64 * 1024)
        val chunkDigest = MessageDigest.getInstance(digestAlgorithm)
        val lenBytes = ByteArray(4)

        fun feedRangeChunks(start: Long, end: Long) {
            var offset = start
            while (offset < end) {
                val chunkLen = minOf(CONTENT_DIGEST_CHUNK_SIZE.toLong(), end - offset).toInt()
                putUint32Le(lenBytes, chunkLen)
                chunkDigest.reset()
                chunkDigest.update(CHUNK_PREFIX_BYTE)
                chunkDigest.update(lenBytes)

                raf.seek(offset)
                var remaining = chunkLen
                while (remaining > 0) {
                    val toRead = minOf(ioBuffer.size, remaining)
                    raf.readFully(ioBuffer, 0, toRead)
                    chunkDigest.update(ioBuffer, 0, toRead)
                    remaining -= toRead
                }
                chunkDigests.add(chunkDigest.digest())
                offset += chunkLen
            }
        }

        feedRangeChunks(0L, sigBlockStart)
        feedRangeChunks(centralDirOffset, eocdOffset)

        var eocdPos = 0
        while (eocdPos < eocdBytes.size) {
            val chunkLen = minOf(CONTENT_DIGEST_CHUNK_SIZE, eocdBytes.size - eocdPos)
            putUint32Le(lenBytes, chunkLen)
            chunkDigest.reset()
            chunkDigest.update(CHUNK_PREFIX_BYTE)
            chunkDigest.update(lenBytes)
            chunkDigest.update(eocdBytes, eocdPos, chunkLen)
            chunkDigests.add(chunkDigest.digest())
            eocdPos += chunkLen
        }

        val topDigest = MessageDigest.getInstance(digestAlgorithm)
        putUint32Le(lenBytes, chunkDigests.size)
        topDigest.update(TOP_LEVEL_PREFIX_BYTE)
        topDigest.update(lenBytes)
        for (cd in chunkDigests) {
            topDigest.update(cd)
        }
        return topDigest.digest()
    }

    private fun findEocdOffset(raf: RandomAccessFile, fileSize: Long): Long? {
        if (fileSize < ZIP_EOCD_MIN_SIZE) return null
        val maxSearch = minOf(fileSize, (ZIP_EOCD_MIN_SIZE + ZIP_EOCD_MAX_COMMENT_SIZE).toLong()).toInt()
        val searchStart = fileSize - maxSearch
        val tail = ByteArray(maxSearch)
        raf.seek(searchStart)
        raf.readFully(tail)
        val bb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        for (i in maxSearch - ZIP_EOCD_MIN_SIZE downTo 0) {
            val sig = bb.getInt(i).toLong() and 0xFFFFFFFFL
            if (sig == ZIP_EOCD_SIGNATURE) {
                val commentLen = bb.getShort(i + 20).toInt() and 0xFFFF
                if (i + ZIP_EOCD_MIN_SIZE + commentLen == maxSearch) {
                    return searchStart + i
                }
            }
        }
        return null
    }

    private fun readUint32Le(raf: RandomAccessFile, offset: Long): Long {
        val buf = ByteArray(4)
        raf.seek(offset)
        raf.readFully(buf)
        return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    private fun readUint64Le(raf: RandomAccessFile, offset: Long): Long {
        val buf = ByteArray(8)
        raf.seek(offset)
        raf.readFully(buf)
        return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun putUint32Le(out: ByteArray, value: Int) {
        out[0] = (value and 0xFF).toByte()
        out[1] = ((value ushr 8) and 0xFF).toByte()
        out[2] = ((value ushr 16) and 0xFF).toByte()
        out[3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readLengthPrefixedSlice(src: ByteBuffer): ByteBuffer? {
        if (src.remaining() < 4) return null
        val len = src.int
        if (len < 0 || len > src.remaining()) return null
        val slice = src.slice().order(ByteOrder.LITTLE_ENDIAN)
        slice.limit(len)
        src.position(src.position() + len)
        return slice
    }

    private fun readLengthPrefixedBytes(src: ByteBuffer): ByteArray? {
        if (src.remaining() < 4) return null
        val len = src.int
        if (len < 0 || len > src.remaining()) return null
        val bytes = ByteArray(len)
        src.get(bytes)
        return bytes
    }
}
