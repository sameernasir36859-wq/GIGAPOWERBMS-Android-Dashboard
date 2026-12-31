package com.solarwatch.bmspro.safety

import com.solarwatch.bmspro.protocol.AndroidBmsParameterCatalog
import com.solarwatch.bmspro.protocol.Jk02Protocol
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyEngineTest {
    @Test
    fun validLfpProfile_passes() {
        val res = SafetyEngine.validateVoltageThresholds(
            VoltageProtectionConfig(
                chemistry = Chemistry.LFP,
                cellOvpV = 3.65,
                cellOvprV = 3.55,
                cellUvprV = 2.80,
                cellUvpV = 2.60,
                powerOffV = 2.45
            )
        )
        assertTrue(res is SafetyCheckResult.Valid)
    }

    @Test
    fun invertedOvpAndOvpr_isBlocked() {
        val res = SafetyEngine.validateVoltageThresholds(
            VoltageProtectionConfig(
                chemistry = Chemistry.LFP,
                cellOvpV = 3.45,
                cellOvprV = 3.55,
                cellUvprV = 2.80,
                cellUvpV = 2.60,
                powerOffV = 2.45
            )
        )
        assertTrue(res is SafetyCheckResult.Blocked)
    }

    @Test
    fun validateParameterWrite_blocksUnsafeLfpOvpAndInvertedTemp() {
        val ovpSpec = AndroidBmsParameterCatalog.ALL_PARAMS.first { it.id == "cell_ovp" }
        val chargeOtpSpec = AndroidBmsParameterCatalog.ALL_PARAMS.first { it.id == "charge_otp" }
        val currentVals = mapOf("cell_ovpr" to "3.55", "charge_otp_recovery" to "45")

        val tooHigh = SafetyEngine.validateParameterWrite(
            spec = ovpSpec,
            rawNextValue = "4.10",
            currentValues = currentVals,
            chemistry = Chemistry.LFP,
            protocolVersion = JkProtocolVersion.JK02_32S
        )
        val invertedOtp = SafetyEngine.validateParameterWrite(
            spec = chargeOtpSpec,
            rawNextValue = "40",
            currentValues = currentVals,
            chemistry = Chemistry.LFP,
            protocolVersion = JkProtocolVersion.JK02_32S
        )

        assertTrue(tooHigh is SafetyCheckResult.Blocked)
        assertTrue(invertedOtp is SafetyCheckResult.Blocked)
    }

    @Test
    fun encodeParameterCommand_maps32sAnd24sVariants() {
        val balStartSpec = AndroidBmsParameterCatalog.ALL_PARAMS.first { it.id == "balance_start_voltage" }
        val chemSpec = AndroidBmsParameterCatalog.ALL_PARAMS.first { it.id == "battery_chemistry" }

        val encoded32 = AndroidBmsParameterCatalog.encodeParameterCommand(balStartSpec, "3.42", JkProtocolVersion.JK02_32S)
        val encoded24 = AndroidBmsParameterCatalog.encodeParameterCommand(balStartSpec, "3.42", JkProtocolVersion.JK02_24S)
        val encodedNcm = AndroidBmsParameterCatalog.encodeParameterCommand(chemSpec, "NCM", JkProtocolVersion.JK02_32S)
        val encodedChem24 = AndroidBmsParameterCatalog.encodeParameterCommand(chemSpec, "LFP", JkProtocolVersion.JK02_24S)

        assertEquals(Triple(0x22, 4, 3420), encoded32)
        assertEquals(Triple(0x26, 4, 3420), encoded24)
        assertEquals(Triple(Jk02Protocol.CMD_PRESET_LIION, 0, 0), encodedNcm)
        assertNull(encodedChem24)
    }
}

