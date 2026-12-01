package dev.snh26.mesh

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Proves the JVM test setup works: JUnit Platform + coroutines-test virtual time. Replace once real tests exist. */
class ToolchainSmokeTest {
    @Test
    fun virtualTimeSkipsDelays() = runTest {
        delay(5_000) // takes ~0 ms of real time under virtual time
        assertEquals(5_000, currentTime)
    }
}
