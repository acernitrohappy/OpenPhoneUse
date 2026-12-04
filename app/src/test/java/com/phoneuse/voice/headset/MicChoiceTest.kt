package com.phoneuse.voice.headset

import com.phoneuse.voice.headset.MicFallback.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** K40-1: which microphone a session uses, and when a headset's microphone is given up for the phone's. */
class MicChoiceTest {
    private val builtin = MicDevice(1, InputKind.BUILTIN)
    private val wired = MicDevice(2, InputKind.WIRED)
    private val usb = MicDevice(3, InputKind.USB)
    private val sco = MicDevice(4, InputKind.BLUETOOTH_SCO)
    private val ble = MicDevice(5, InputKind.BLE)

    @Test fun `auto takes a Bluetooth headset and needs its call-audio link`() {
        assertEquals(MicPlan.Device(sco, needsRoute = true), MicChoice.plan(MicMode.AUTO, listOf(builtin, sco)))
        assertEquals(MicPlan.Device(ble, needsRoute = true), MicChoice.plan(MicMode.AUTO, listOf(builtin, ble)))
    }

    @Test fun `a cable wins over Bluetooth and needs no link, LE Audio wins over classic Bluetooth`() {
        assertEquals(MicPlan.Device(wired, needsRoute = false), MicChoice.plan(MicMode.AUTO, listOf(builtin, sco, wired)))
        assertEquals(MicPlan.Device(usb, needsRoute = false), MicChoice.plan(MicMode.HEADSET, listOf(sco, usb, builtin)))
        assertEquals(MicPlan.Device(ble, needsRoute = true), MicChoice.plan(MicMode.AUTO, listOf(sco, ble, builtin)))
    }

    @Test fun `without a headset auto and headset leave it to Android`() {
        assertEquals(MicPlan.System, MicChoice.plan(MicMode.AUTO, listOf(builtin)))
        assertEquals(MicPlan.System, MicChoice.plan(MicMode.HEADSET, listOf(builtin)))
        assertEquals(MicPlan.System, MicChoice.plan(MicMode.AUTO, emptyList()))
    }

    @Test fun `phone pins the built-in microphone even with headsets connected`() {
        assertEquals(MicPlan.Device(builtin, needsRoute = false), MicChoice.plan(MicMode.PHONE, listOf(wired, sco, builtin)))
        assertEquals(MicPlan.System, MicChoice.plan(MicMode.PHONE, listOf(sco)))
        assertEquals(MicPlan.Device(builtin, needsRoute = false), MicChoice.phoneOnly(listOf(sco, builtin)))
    }

    @Test fun `an unknown stored mode is auto, the default`() {
        assertEquals(MicMode.AUTO, MicMode.of(null))
        assertEquals(MicMode.AUTO, MicMode.of("SPEAKER"))
        assertEquals(MicMode.HEADSET, MicMode.of("HEADSET"))
        assertEquals(MicMode.AUTO, HeadsetSettings.MIC_MODE_DEFAULT)
        assertEquals(false, HeadsetSettings.BUTTON_CALL_DEFAULT)
    }

    @Test fun `fall back after about 1,5 s without the link or without sound`() {
        val bt = MicPlan.Device(sco, needsRoute = true)
        assertEquals(1_500L, MicFallback.windowMs(MicMode.AUTO))
        assertEquals(Verdict.WAIT, MicFallback.verdict(bt, MicMode.AUTO, 1_000, routeUp = false, heard = false))
        assertEquals(Verdict.FALL_BACK, MicFallback.verdict(bt, MicMode.AUTO, 1_500, routeUp = false, heard = false))
        assertEquals(Verdict.FALL_BACK, MicFallback.verdict(bt, MicMode.AUTO, 1_500, routeUp = true, heard = false))
        assertEquals(Verdict.KEEP, MicFallback.verdict(bt, MicMode.AUTO, 1_500, routeUp = true, heard = true))
        // "Headset" waits longer for slow headsets.
        assertEquals(Verdict.WAIT, MicFallback.verdict(bt, MicMode.HEADSET, 1_500, routeUp = false, heard = false))
        assertEquals(Verdict.FALL_BACK, MicFallback.verdict(bt, MicMode.HEADSET, 3_000, routeUp = false, heard = false))
    }

    @Test fun `the phone's own microphone is never given up`() {
        assertEquals(Verdict.KEEP, MicFallback.verdict(MicPlan.System, MicMode.AUTO, 10_000, routeUp = false, heard = false))
        assertEquals(Verdict.KEEP, MicFallback.verdict(MicPlan.Device(builtin, false), MicMode.PHONE, 10_000, routeUp = false, heard = false))
        // A wired headset needs no link; only sound counts.
        assertEquals(Verdict.FALL_BACK, MicFallback.verdict(MicPlan.Device(wired, false), MicMode.AUTO, 1_500, routeUp = false, heard = false))
        assertEquals(Verdict.KEEP, MicFallback.verdict(MicPlan.Device(wired, false), MicMode.AUTO, 1_500, routeUp = false, heard = true))
    }
}
