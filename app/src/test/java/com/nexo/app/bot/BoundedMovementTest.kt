package com.nexo.app.bot

import com.google.common.truth.Truth.assertThat
import com.nexo.app.testing.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BoundedMovementTest {

    @Test
    fun `boundedStep returns current when target equals current`() {
        val c = Vec3(10f, 64f, -5f)
        assertThat(BotMovementMath.boundedStep(c, c)).isEqualTo(c)
    }

    @Test
    fun `boundedStep returns target when within maxStep`() {
        val c = Vec3(0f, 0f, 0f)
        val t = Vec3(0.1f, 0f, 0f) // 0.1 blocks < 0.25 default
        assertThat(BotMovementMath.boundedStep(c, t)).isEqualTo(t)
    }

    @Test
    fun `boundedStep clamps to maxStep along the line`() {
        val c = Vec3(0f, 0f, 0f)
        val t = Vec3(10f, 0f, 0f)
        val step = BotMovementMath.boundedStep(c, t, 0.25f)
        // Exactly 0.25 blocks along +x
        assertThat(step.x).isWithin(1e-4f).of(0.25f)
        assertThat(step.y).isEqualTo(0f)
        assertThat(step.z).isEqualTo(0f)
    }

    @Test
    fun `boundedStep clamps in 3D (diagonal)`() {
        val c = Vec3(0f, 0f, 0f)
        val t = Vec3(3f, 4f, 0f) // distance 5
        val step = BotMovementMath.boundedStep(c, t, 0.25f) // ratio 0.05
        assertThat(step.x).isWithin(1e-4f).of(0.15f)
        assertThat(step.y).isWithin(1e-4f).of(0.20f)
        assertThat(step.z).isEqualTo(0f)
        val len = kotlin.math.sqrt(step.x.toDouble() * step.x + step.y.toDouble() * step.y + step.z.toDouble() * step.z)
        assertThat(len).isWithin(1e-4).of(0.25)
    }

    @Test
    fun `boundedStep clamps in y dimension too`() {
        val c = Vec3(0f, 0f, 0f)
        val t = Vec3(0f, 10f, 0f)
        val step = BotMovementMath.boundedStep(c, t, 0.25f)
        assertThat(step.y).isWithin(1e-4f).of(0.25f)
        assertThat(step.x).isEqualTo(0f)
        assertThat(step.z).isEqualTo(0f)
    }

    @Test
    fun `boundedStep default maxStep is a quarter block`() {
        val c = Vec3(0f, 0f, 0f)
        val t = Vec3(1f, 0f, 0f)
        val step = BotMovementMath.boundedStep(c, t)
        assertThat(step.x).isWithin(1e-4f).of(0.25f)
    }

    @Test
    fun `boundedStep rejects maxStep at or below zero`() {
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 0f), 0f)
        }
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 0f), -0.1f)
        }
    }

    @Test
    fun `boundedStep rejects maxStep above half a block`() {
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 0f), 0.51f)
        }
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 0f), Float.POSITIVE_INFINITY)
        }
    }

    @Test
    fun `boundedStep rejects maxStep NaN`() {
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, 0f, 0f), Vec3(1f, 0f, 0f), Float.NaN)
        }
    }

    @Test
    fun `boundedStep rejects non-finite coordinates`() {
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(Float.NaN, 0f, 0f), Vec3(1f, 0f, 0f))
        }
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, 0f, 0f), Vec3(Float.POSITIVE_INFINITY, 0f, 0f))
        }
        assertThrows<IllegalArgumentException> {
            BotMovementMath.boundedStep(Vec3(0f, Float.NEGATIVE_INFINITY, 0f), Vec3(1f, 0f, 0f))
        }
    }

    @Test
    fun `boundedStep accepts maxStep of exactly half a block`() {
        val c = Vec3(0f, 0f, 0f)
        val t = Vec3(1f, 0f, 0f)
        val step = BotMovementMath.boundedStep(c, t, 0.5f)
        assertThat(step.x).isWithin(1e-4f).of(0.5f)
    }
}
