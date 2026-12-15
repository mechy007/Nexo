package com.nexo.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class JoystickMathTest {

    @Test
    fun `center returns zero vector`() {
        val (s, f) = JoystickMath.normalize(0f, 0f, 100f)
        assertThat(s).isEqualTo(0f)
        assertThat(f).isEqualTo(0f)
    }

    @Test
    fun `deadzone returns zero vector`() {
        val (s, f) = JoystickMath.normalize(5f, 5f, 100f)
        assertThat(s).isEqualTo(0f)
        assertThat(f).isEqualTo(0f)
    }

    @Test
    fun `pure strafe clamps to range`() {
        val (s, f) = JoystickMath.normalize(100f, 0f, 100f)
        assertThat(s).isWithin(1e-4f).of(1f)
        assertThat(f).isEqualTo(0f)
    }

    @Test
    fun `pure forward clamps to range`() {
        val (s, f) = JoystickMath.normalize(0f, -100f, 100f)
        assertThat(s).isEqualTo(0f)
        assertThat(f).isWithin(1e-4f).of(1f)
    }

    @Test
    fun `diagonal normalizes to unit length`() {
        val (s, f) = JoystickMath.normalize(70f, -70f, 100f)
        val len = kotlin.math.sqrt(s.toDouble() * s + f.toDouble() * f).toFloat()
        assertThat(len).isWithin(1e-4f).of(1f)
    }

    @Test
    fun `beyond radius clamps to limit then normalizes`() {
        val (s, f) = JoystickMath.normalize(1000f, -1000f, 100f)
        val len = kotlin.math.sqrt(s.toDouble() * s + f.toDouble() * f).toFloat()
        assertThat(len).isWithin(1e-4f).of(1f)
    }

    @Test
    fun `negative strafe maps to negative`() {
        val (s, _) = JoystickMath.normalize(-100f, 0f, 100f)
        assertThat(s).isWithin(1e-4f).of(-1f)
    }

    @Test
    fun `negative forward maps to negative`() {
        val (_, f) = JoystickMath.normalize(0f, 100f, 100f)
        assertThat(f).isWithin(1e-4f).of(-1f)
    }
}
