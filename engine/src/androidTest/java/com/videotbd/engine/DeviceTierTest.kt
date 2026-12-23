package com.videotbd.engine

import android.os.PowerManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Device tiers, thermal throttling and the preview caps they drive. */
@RunWith(AndroidJUnit4::class)
class DeviceTierTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val gib = 1L shl 30

    @After
    fun reset() {
        DeviceTier.override = null
        Thermal.override = null
    }

    @Test
    fun thisPhoneIsHigh() {
        val f = DeviceTier.facts(ctx)
        Log.i(TAG, "facts: $f -> ${DeviceTier.classify(f)}")
        assertTrue("RAM ${f.totalRamBytes}", f.totalRamBytes > 4 * gib)
        assertTrue("cores ${f.cores}", f.cores >= 8)
        assertEquals(DeviceTier.Tier.HIGH, DeviceTier.tier(ctx))
        val p = DeviceTier.profile(ctx)
        assertEquals(6, p.maxDecoders)
        assertTrue(p.allow4kExport)
    }

    @Test
    fun simulatedLowRamIsLow() {
        val real = DeviceTier.facts(ctx)
        assertEquals(DeviceTier.Tier.LOW, DeviceTier.classify(real.copy(totalRamBytes = 3 * gib)))
        assertEquals(DeviceTier.Tier.LOW, DeviceTier.classify(real.copy(lowRamDevice = true)))
        assertEquals(DeviceTier.Tier.LOW, DeviceTier.classify(real.copy(cores = 4)))
        // 6 GB, no flagship SoC: mid.
        assertEquals(DeviceTier.Tier.MID, DeviceTier.classify(real.copy(totalRamBytes = (5.5 * gib).toLong(), socModel = "SM7325")))
        // 8 GB without 4K decoding nor a known SoC: mid; with a flagship SoC: high.
        assertEquals(DeviceTier.Tier.MID, DeviceTier.classify(real.copy(totalRamBytes = (7.4 * gib).toLong(), hwDecode4k = false, socModel = "")))
        assertEquals(DeviceTier.Tier.HIGH, DeviceTier.classify(real.copy(totalRamBytes = (7.4 * gib).toLong(), hwDecode4k = false, socModel = "SM8650")))

        val low = DeviceTier.profileFor(DeviceTier.Tier.LOW)
        assertEquals("tiny", low.whisperModel)
        assertEquals(720, low.exportShortSide)
        assertFalse(low.allow4kExport)
        DeviceTier.override = DeviceTier.Tier.LOW
        assertEquals(low, DeviceTier.profile(ctx))
    }

    @Test
    fun flagshipSocs() {
        for (s in listOf("SM8750", "SM8650", "SM8550", "MT6989", "Tensor G4")) assertTrue(s, DeviceTier.isFlagshipSoc(s))
        for (s in listOf("SM7325", "SM8350", "MT6877", "Tensor G2", "")) assertFalse(s, DeviceTier.isFlagshipSoc(s))
    }

    @Test
    fun thermalPausePerStatus() {
        assertEquals(0L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_NONE))
        assertEquals(0L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(0L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(20L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(80L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_CRITICAL))
        assertEquals(200L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_EMERGENCY))
        assertEquals(200L, Thermal.exportPauseMs(PowerManager.THERMAL_STATUS_SHUTDOWN))

        Thermal.init(ctx)
        Log.i(TAG, "thermal status now: ${Thermal.name(Thermal.status)}")
        Thermal.override = PowerManager.THERMAL_STATUS_MODERATE
        assertFalse(Thermal.isHot)
        assertEquals(0L, Thermal.exportPauseMs())
        Thermal.override = PowerManager.THERMAL_STATUS_SEVERE
        assertTrue(Thermal.isHot)
        assertEquals(20L, Thermal.init(ctx).exportPauseMs())
        Thermal.override = PowerManager.THERMAL_STATUS_CRITICAL
        assertEquals(80L, Thermal.exportPauseMs())
    }

    @Test
    fun previewCapsByTierAndHeat() {
        val high = DeviceTier.profileFor(DeviceTier.Tier.HIGH)
        val low = DeviceTier.profileFor(DeviceTier.Tier.LOW)
        assertEquals(1920, Player.previewCap(high, hot = false))
        assertEquals(1280, Player.previewCap(high, hot = true))
        assertEquals(640, Player.previewCap(low, hot = true))
        // A 16:9 canvas filling a 1440 px wide view.
        assertEquals(1440 to 810, Player.renderSize(1440, 810, Player.previewCap(high, false)))
        assertEquals(1280 to 720, Player.renderSize(1440, 810, Player.previewCap(high, true)))
        assertEquals(960 to 540, Player.renderSize(1440, 810, Player.previewCap(low, false)))
        // Portrait 9:16.
        assertEquals(540 to 960, Player.renderSize(1080, 1920, 960))
    }

    @Test
    fun playerDecodersCappedByTier() {
        for (tier in DeviceTier.Tier.entries) {
            DeviceTier.override = tier
            val player = Player(ctx)
            try {
                assertEquals("$tier", DeviceTier.profileFor(tier).maxDecoders, player.compositorMaxDecoders())
            } finally {
                player.release()
            }
        }
    }

    companion object { const val TAG = "TierTest" }
}
