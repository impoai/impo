package ai.impo.ui

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallAudioRouteTest {
    @Test fun aConnectedHeadsetWinsOverTheSpeaker() {
        assertNull(callHeadset(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, callHeadset(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)))
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, callHeadset(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET)))
    }
}
