package com.polyphemus.feature.game

import com.polyphemus.core.model.CarState
import com.polyphemus.core.model.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CarJuiceTest {

    /** Droop 4 m below the underside, 1.8 m of tuck above it: 5.8 m of travel in all. */
    private val travel = 4f
    private val bump = 1.8f
    private val span = travel + bump
    private val halfH = 1.6f
    private val rest = 0.58f
    private val r = 3.6f
    private val dt = 1f / 60f

    private fun car(
        rearComp: Float = rest,
        frontComp: Float = rest,
        airborne: Boolean = false,
        impulse: Float = 0f,
    ): CarState {
        val y = 10f
        val extR = travel - rearComp * span
        val extF = travel - frontComp * span
        return CarState(
            x = 0f, y = y, angle = 0f, vx = 20f, vy = 0f, angularVelocity = 0f,
            rearX = -12.6f, rearY = y - halfH - extR, rearAngle = 0f, rearOmega = 0f, rearContact = !airborne,
            frontX = 12.6f, frontY = y - halfH - extF, frontAngle = 0f, frontOmega = 0f, frontContact = !airborne,
            rpm = 0f, throttleApplied = 0f, impactImpulse = impulse, roughness = 0f,
            airborne = airborne, distanceM = 0f, run = RunState.Running, elapsedS = 0f,
            rearCompression = rearComp, frontCompression = frontComp, restCompression = rest,
        )
    }

    private fun juice(s: CarState = car()) = CarJuice(travel, bump, r).also { it.start(s) }

    @Test
    fun `at rest the body sits on its solved pose`() {
        val j = juice()
        repeat(60) { j.observe(car(), dt) }
        assertEquals(0f, j.dropM, 1e-4f)
        assertEquals(0f, j.pitch, 1e-4f)
        assertEquals(1f, j.squash, 0f)
        assertEquals("rest extension measured off the poses", travel - rest * span, j.restExtM, 1e-3f)
    }

    @Test
    fun `compression is drawn at half again its solved size`() {
        val j = juice()
        j.observe(car(0.75f, 0.75f), dt)
        assertEquals(0.5f * (0.75f - rest) * span, j.dropM, 1e-3f)
    }

    @Test
    fun `a loaded rear pitches the nose up`() {
        val j = juice()
        j.observe(car(0.75f, rest), dt)
        assertTrue("pitch ${j.pitch}", j.pitch > 0f)
        j.observe(car(rest, 0.75f), dt)
        assertTrue("pitch ${j.pitch}", j.pitch < 0f)
    }

    @Test
    fun `a landing dips the body, squashes it, and both settle`() {
        val j = juice(car(airborne = true))
        j.observe(car(airborne = true), dt)
        j.observe(car(impulse = 300f), dt)
        assertTrue("squash ${j.squash}", j.squash < 1f)
        var peak = 0f
        repeat(6) {
            j.observe(car(), dt)
            peak = maxOf(peak, j.dropM)
        }
        assertTrue("dip $peak", peak > 0.3f)
        repeat(90) { j.observe(car(), dt) }
        assertEquals(1f, j.squash, 0f)
        assertTrue("settled to ${j.dropM}", abs(j.dropM) < 0.02f)
    }

    @Test
    fun `repeated hard landings stay inside the bound`() {
        val j = juice()
        var worst = 0f
        repeat(40) {
            j.observe(car(airborne = true), dt)
            j.observe(car(impulse = 5_000f), dt)
            worst = maxOf(worst, abs(j.dropM))
        }
        assertTrue("drop $worst", worst <= 0.35f * r + 1e-4f)
    }

    @Test
    fun `near the bump stop the body is never drawn through it`() {
        val j = juice()
        j.observe(car(0.99f, 0.99f), dt)
        assertTrue("drop ${j.dropM}", j.dropM <= 0f)
    }

    @Test
    fun `a non-finite or empty step changes nothing`() {
        val j = juice()
        j.observe(car(0.75f, 0.75f), dt)
        val before = j.dropM
        j.observe(car(rest, rest), Float.NaN)
        j.observe(car(rest, rest), 0f)
        assertEquals(before, j.dropM, 0f)
    }

    @Test
    fun `the nitro flame swells while it burns and dies after`() {
        val j = juice()
        assertEquals(0f, j.boostK, 0f)
        assertTrue(j.boostAgeS.isInfinite())
        j.observe(car().copy(boosting = true), dt)
        assertTrue("first frame ${j.boostK}", j.boostK > 0f && j.boostK < 1f)
        repeat(6) { j.observe(car().copy(boosting = true), dt) }
        assertEquals(1f, j.boostK, 0f)
        repeat(15) { j.observe(car(), dt) }
        assertEquals(0f, j.boostK, 0f)
    }

    @Test
    fun `a flame lit from cold bursts and a flicker does not`() {
        val j = juice()
        j.observe(car().copy(boosting = true), dt)
        assertEquals(0f, j.boostAgeS, 0f)
        repeat(30) { j.observe(car().copy(boosting = true), dt) }
        val age = j.boostAgeS
        j.observe(car(), dt)
        j.observe(car().copy(boosting = true), dt)
        assertTrue("age ${j.boostAgeS}", j.boostAgeS > age)
        repeat(30) { j.observe(car(), dt) }
        j.observe(car().copy(boosting = true), dt)
        assertEquals(0f, j.boostAgeS, 0f)
    }
}
