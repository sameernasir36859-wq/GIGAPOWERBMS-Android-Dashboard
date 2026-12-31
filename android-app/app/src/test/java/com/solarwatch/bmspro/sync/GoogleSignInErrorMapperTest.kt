package com.solarwatch.bmspro.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleSignInErrorMapperTest {

    @Test
    fun acceptsGenuineWebClientId() {
        val error = GoogleSignInErrorMapper.validateWebClientId(
            "295147969659-7uomptdl6dijsc22dmbjnovajt18077o.apps.googleusercontent.com"
        )
        assertNull(error)
    }

    @Test
    fun rejectsMissingPlaceholderAndMalformedClientIds() {
        assertNotNull(GoogleSignInErrorMapper.validateWebClientId(null))
        assertNotNull(GoogleSignInErrorMapper.validateWebClientId("   "))
        assertNotNull(GoogleSignInErrorMapper.validateWebClientId("REPLACE_WITH_CLIENT_ID.apps.googleusercontent.com"))
        assertNotNull(GoogleSignInErrorMapper.validateWebClientId("YOUR_WEB_CLIENT_ID.apps.googleusercontent.com"))
        assertNotNull(GoogleSignInErrorMapper.validateWebClientId("not-a-google-client-id"))
    }

    @Test
    fun mapsAuthAndCredentialErrorsToActionableMessages() {
        val netMsg = GoogleSignInErrorMapper.mapAuthError(
            errorCode = "ERROR_NETWORK_REQUEST_FAILED",
            rawMessage = "offline",
            exceptionClass = "FirebaseNetworkException"
        )
        assertTrue(netMsg.contains("Network unavailable"))
        assertTrue(netMsg.contains("exception=FirebaseNetworkException"))
        assertTrue(netMsg.contains("code=ERROR_NETWORK_REQUEST_FAILED"))
        assertTrue(netMsg.contains("message=offline"))

        val shaMsg = GoogleSignInErrorMapper.mapCredentialError("GetCredentialException", "10: DEVELOPER_ERROR")
        assertTrue(shaMsg.contains("SHA-1"))
        assertTrue(shaMsg.contains("errorCode=10"))
        assertTrue(shaMsg.contains("exception=GetCredentialException"))
        assertFalse(shaMsg.contains("No Google account available"))

        val noCredMsg = GoogleSignInErrorMapper.mapCredentialError(
            typeName = "NoCredentialException",
            rawMessage = null,
            providerType = "android.credentials.GetCredentialException.TYPE_NO_CREDENTIAL"
        )
        assertTrue(noCredMsg.contains("no selectable Google credential"))
        assertTrue(noCredMsg.contains("exception=NoCredentialException"))
        assertTrue(noCredMsg.contains("TYPE_NO_CREDENTIAL"))
        assertFalse(noCredMsg.contains("No Google account available"))
    }

    @Test
    fun classifiesDeveloperConsole28444InsideNoCredentialExceptionAsConfiguration() {
        val info = GoogleSignInErrorMapper.buildCredentialFailure(
            typeName = "NoCredentialException",
            rawMessage = "[28444] Developer console is not set up correctly.",
            providerType = "android.credentials.GetCredentialException.TYPE_NO_CREDENTIAL",
            flowName = "GetSignInWithGoogleOption"
        )
        assertEquals(CredentialErrorCategory.CONFIGURATION, info.category)
        assertEquals("28444", info.errorCode)
        assertTrue(info.userMessage.contains("configuration error"))
        assertTrue(info.userMessage.contains("flow=GetSignInWithGoogleOption"))
        assertTrue(info.userMessage.contains("exception=NoCredentialException"))
        assertTrue(info.userMessage.contains("errorCode=28444"))
        assertFalse(info.userMessage.contains("No Google account available"))
        assertFalse(GoogleSignInErrorMapper.shouldAttemptFallback(info.typeName, info.rawMessage, info.providerType))
    }

    @Test
    fun separatesNetworkThrottledProviderAndInterruptedErrors() {
        assertEquals(
            CredentialErrorCategory.NETWORK,
            GoogleSignInErrorMapper.classifyCredentialError("NoCredentialException", "7: Network error occurred")
        )
        assertEquals(
            "7",
            GoogleSignInErrorMapper.extractProviderErrorCode("7: Network error occurred")
        )
        assertEquals(
            CredentialErrorCategory.THROTTLED,
            GoogleSignInErrorMapper.classifyCredentialError("NoCredentialException", "16: [28436] Cannot find a matching credential")
        )
        assertEquals(
            "28436",
            GoogleSignInErrorMapper.extractProviderErrorCode("16: [28436] Cannot find a matching credential")
        )
        assertEquals(
            CredentialErrorCategory.PROVIDER_UNAVAILABLE,
            GoogleSignInErrorMapper.classifyCredentialError("GetCredentialUnsupportedException", "Unsupported")
        )
        assertEquals(
            CredentialErrorCategory.INTERRUPTED,
            GoogleSignInErrorMapper.classifyCredentialError("GetCredentialInterruptedException", "Interrupted")
        )
        assertTrue(GoogleSignInErrorMapper.shouldAttemptFallback("NoCredentialException", "No credentials available"))
        assertTrue(GoogleSignInErrorMapper.shouldAttemptFallback("GetCredentialUnsupportedException", "Unsupported"))
        assertFalse(GoogleSignInErrorMapper.shouldAttemptFallback("GetCredentialInterruptedException", "Interrupted"))
    }

    @Test
    fun picksMoreDiagnosticErrorAndRetainsBothFlowSummaries() {
        val primary = GoogleSignInErrorMapper.buildCredentialFailure(
            typeName = "NoCredentialException",
            rawMessage = "No credentials available",
            flowName = "GetSignInWithGoogleOption"
        )
        val fallback = GoogleSignInErrorMapper.buildCredentialFailure(
            typeName = "NoCredentialException",
            rawMessage = "[28444] Developer console is not set up correctly.",
            flowName = "GetGoogleIdOption"
        )
        val chosen = GoogleSignInErrorMapper.pickMostDiagnosticError(primary, fallback)
        assertEquals(CredentialErrorCategory.CONFIGURATION, chosen.category)
        assertTrue(chosen.userMessage.contains("flow=GetGoogleIdOption"))
        assertTrue(chosen.userMessage.contains("errorCode=28444"))
        assertTrue(chosen.userMessage.contains("Secondary attempt:"))
        assertTrue(chosen.userMessage.contains("flow=GetSignInWithGoogleOption"))
    }
}
