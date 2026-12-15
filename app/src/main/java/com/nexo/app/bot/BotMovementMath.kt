package com.nexo.app.bot

/**
 * Pure movement math for bot navigation: yaw/pitch computation and directional
 * step vectors. Independent of bedrock-codec so it can be unit-tested on the JVM.
 */
object BotMovementMath {

    /**
     * Yaw (degrees) and pitch (degrees) from `from` to `to`.
     * Yaw is clamped to [-180, 180], pitch to [-90, 90].
     */
    fun yawPitchTo(from: Vec3, to: Vec3): Pair<Float, Float> {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dz = to.z - from.z
        val horiz = kotlin.math.sqrt(dx * dx + dz * dz).toFloat()
        val yaw = (kotlin.math.toDegrees(kotlin.math.atan2(dx.toDouble(), dz.toDouble())).toFloat() - 90f)
            .coerceIn(-180f, 180f)
        val pitch = (-kotlin.math.toDegrees(kotlin.math.atan2(dy.toDouble(), horiz.toDouble())).toFloat())
            .coerceIn(-90f, 90f)
        return yaw to pitch
    }

    /**
     * Normalized (x, z) direction from `from` to `to` in [-1, 1].
     */
    fun directionTo(from: Vec3, to: Vec3): Pair<Float, Float> {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val len = kotlin.math.sqrt(dx.toDouble() * dx + dz.toDouble() * dz)
        return if (len > 0.0001) (dx / len).toFloat() to (dz / len).toFloat() else 0f to 0f
    }
}
