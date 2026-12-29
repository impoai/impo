package ai.impo.nativebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SileroKernelsTest {
    private val m4Emulator = SileroKernels.features(
        "Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm jscvt fcma lrcpc dcpop " +
            "sha3 asimddp sha512 asimdfhm dit uscat ilrcpc flagm sb paca pacg dcpodp sve2 flagm2 frint svei8mm svebf16 bf16 afp " +
            "smei16i64 smef64f64 smei8i32 smef16f32 smeb16f32 smef32f32 ebf16 sveebf16 sve2p1 sme2 sme2p1 smei16i32 smebi32i32 " +
            "smeb16b16 smef16f16\n",
    )
    private val smePhone = SileroKernels.features(
        "Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm jscvt fcma lrcpc dcpop " +
            "sha3 asimddp sha512 sve asimdfhm dit uscat ilrcpc flagm sb paca pacg dcpodp sve2 flagm2 frint svei8mm svebf16 " +
            "i8mm bf16 bti afp sme smei16i64 smef64f64 smei8i32 smef16f32 smeb16f32 smef32f32 smefa64 ebf16 sveebf16 sme2 sme2p1\n",
    )
    private val plainPhone = SileroKernels.features("Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics asimddp i8mm bf16\n")

    @Test fun anEmulatorNeverGetsKleidiAi() {
        assertTrue(SileroKernels.avoidKleidiAi("ranchu", m4Emulator))
        assertTrue(SileroKernels.avoidKleidiAi("ranchu", emptySet()))
        assertTrue(SileroKernels.avoidKleidiAi("goldfish", plainPhone))
    }

    @Test fun smeExtensionsWithoutSmeItselfMeanSmeCannotRun() {
        assertTrue(SileroKernels.avoidKleidiAi("qcom", m4Emulator))
        assertTrue(SileroKernels.avoidKleidiAi("qcom", setOf("fp", "asimd", "sme2")))
    }

    @Test fun phonesKeepTheFastPath() {
        assertFalse(SileroKernels.avoidKleidiAi("mt6993", smePhone))
        assertFalse(SileroKernels.avoidKleidiAi("qcom", plainPhone))
        assertFalse(SileroKernels.avoidKleidiAi("qcom", emptySet()))
    }

    @Test fun featuresComeFromEveryProcessorBlock() {
        val cpuinfo = "processor\t: 0\nBogoMIPS\t: 48.00\nFeatures\t: fp asimd\nCPU implementer\t: 0x61\n\n" +
            "processor\t: 1\nFeatures\t: fp asimd sme sme2\n"
        assertEquals(setOf("fp", "asimd", "sme", "sme2"), SileroKernels.features(cpuinfo))
        assertEquals(emptySet<String>(), SileroKernels.features("processor\t: 0\n"))
        assertFalse("sme" in m4Emulator)
        assertTrue("sme2" in m4Emulator)
    }
}
