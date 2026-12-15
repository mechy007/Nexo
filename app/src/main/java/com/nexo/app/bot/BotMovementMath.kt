package com.nexo.app.bot

/**
 * Pure movement math for bot navigation: yaw/pitch computation and directional
 * step vectors. Independent of bedrock-codec so it can be unit-tested on the JVM.
 */
object BotMovementMath {

    /**
     * Yaw (degrees) and pitch (degrees) from `from` to `to`.
     * Yaw is wrapped to [-180, 180], pitch to [-90, 90].
     * When `from` and `to` share the same x,z there is no meaningful heading, so yaw is 0.
     * Negative zero is normalized to positive zero so Truth `isEqualTo(0f)` holds.
     */
    fun yawPitchTo(from: Vec3, to: Vec3): Pair<Float, Float> {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dz = to.z - from.z
        val horiz = Math.sqrt(dx.toDouble() * dx + dz.toDouble() * dz).toFloat()

        val yaw = if (horiz < 1e-4f) 0f else wrapYaw(
            Math.toDegrees(Math.atan2(dx.toDouble(), dz.toDouble())).toFloat() - 90f
        )
        val pitch = normalizeZero(
            -Math.toDegrees(Math.atan2(dy.toDouble(), horiz.toDouble())).toFloat().coerceIn(-90f, 90f)
        )
        return yaw to pitch
    }

    /** Wrap degrees into [-180, 180] (modular, not clamped). */
    private fun wrapYaw(deg: Float): Float = normalizeZero(((deg % 360f) + 540f) % 360f - 180f)

    /** Turn -0.0f into 0.0f; leave everything else unchanged. */
    private fun normalizeZero(v: Float): Float = if (v == 0f) 0f else v

    /**
     * Normalized (x, z) direction from `from` to `to` in [-1, 1].
     */
    fun directionTo(from: Vec3, to: Vec3): Pair<Float, Float> {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val len = Math.sqrt(dx.toDouble() * dx + dz.toDouble() * dz)
        return if (len > 0.0001) (dx / len).toFloat() to (dz / len).toFloat() else 0f to 0f
    }
}
