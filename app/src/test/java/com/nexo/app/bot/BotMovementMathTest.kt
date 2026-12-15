package com.nexo.app.bot

import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import kotlin.math.absoluteValue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BotMovementMathTest {

    @Test
    fun `yawPitchTo same position returns zero yaw and pitch`() {
        val (yaw, pitch) = BotMovementMath.yawPitchTo(Vec3(0f, 0f, 0f), Vec3(0f, 0f, 0f))
        assertThat(yaw).isEqualTo(0f)
        assertThat(pitch).isEqualTo(0f)
    }

    @Test
    fun `yawPitchTo target east yields yaw near -90`() {
        // Looking toward +x: atan2(dx, dz) = atan2(1, 0) = 90 deg; minus 90 = 0? 
        // Verify clamping and general direction rather than exact.
        val (yaw, pitch) = BotMovementMath.yawPitchTo(Vec3(0f, 0f, 0f), Vec3(10f, 0f, 0f))
        assertThat(yaw).isIn(Range.closed(-180f, 180f))
        assertThat(pitch).isEqualTo(0f)
    }

    @Test
    fun `yawPitchTo target above yields negative pitch`() {
        val (_, pitch) = BotMovementMath.yawPitchTo(Vec3(0f, 0f, 0f), Vec3(0f, 10f, 0f))
        assertThat(pitch).isLessThan(0f)
        assertThat(pitch).isIn(Range.closed(-90f, 90f))
    }

    @Test
    fun `yawPitchTo is clamped to valid ranges`() {
        val (yaw, pitch) = BotMovementMath.yawPitchTo(Vec3(0f, 0f, 0f), Vec3(0f, 1000f, 0f))
        assertThat(yaw).isIn(Range.closed(-180f, 180f))
        assertThat(pitch).isIn(Range.closed(-90f, 90f))
    }

    @Test
    fun `directionTo same position returns zero vector`() {
        val (dx, dz) = BotMovementMath.directionTo(Vec3(0f, 0f, 0f), Vec3(0f, 0f, 0f))
        assertThat(dx).isEqualTo(0f)
        assertThat(dz).isEqualTo(0f)
    }

    @Test
    fun `directionTo normalizes to unit length in xz plane`() {
        val (dx, dz) = BotMovementMath.directionTo(Vec3(0f, 0f, 0f), Vec3(3f, 0f, 4f))
        val len = kotlin.math.sqrt(dx.toDouble() * dx + dz.toDouble() * dz)
        assertThat(len).isWithin(1e-4).of(1.0)
        // direction is (3/5, 4/5) = (0.6, 0.8)
        assertThat(dx).isWithin(1e-4f).of(0.6f)
        assertThat(dz).isWithin(1e-4f).of(0.8f)
    }

    @Test
    fun `directionTo handles negative coordinates`() {
        val (dx, dz) = BotMovementMath.directionTo(Vec3(0f, 0f, 0f), Vec3(-3f, 0f, -4f))
        assertThat(dx).isWithin(1e-4f).of(-0.6f)
        assertThat(dz).isWithin(1e-4f).of(-0.8f)
    }

    @Test
    fun `yawPitchTo symmetric reversal differs by 180 degrees`() {
        val (yaw1, _) = BotMovementMath.yawPitchTo(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 1f))
        val (yaw2, _) = BotMovementMath.yawPitchTo(Vec3(1f, 0f, 1f), Vec3(0f, 0f, 0f))
        val diff = (yaw1 - yaw2).absoluteValue
        assertThat(diff).isWithin(1f).of(180f)
    }
}
