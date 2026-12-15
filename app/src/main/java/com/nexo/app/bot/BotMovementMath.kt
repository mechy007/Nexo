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

    /**
     * Compute a single bounded movement step from `current` toward `target`.
     *
     * Moves at most `maxStep` blocks (3D Euclidean) toward the target; if the
     * target is within `maxStep` the result is exactly `target`. Validates that
     * `maxStep` is in (0f, 0.5f] and that all coordinates are finite, throwing
     * [IllegalArgumentException] otherwise — never lets a runaway step reach the
     * network. Mirrors MinePilot-AI's MovementExecutor bounding.
     */
    fun boundedStep(current: Vec3, target: Vec3, maxStep: Float = 0.25f): Vec3 {
        if (!maxStep.isFinite() || maxStep <= 0f || maxStep > 0.5f) {
            throw IllegalArgumentException("Unsafe movement step: $maxStep (must be in (0f, 0.5f])")
        }
        if (!current.x.isFinite() || !current.y.isFinite() || !current.z.isFinite() ||
            !target.x.isFinite() || !target.y.isFinite() || !target.z.isFinite()) {
            throw IllegalArgumentException("Non-finite movement coordinates: current=$current target=$target")
        }

        val dx = target.x - current.x
        val dy = target.y - current.y
        val dz = target.z - current.z
        val distance = Math.sqrt(dx.toDouble() * dx + dy.toDouble() * dy + dz.toDouble() * dz).toFloat()

        if (distance == 0f) return current
        if (distance <= maxStep) return target

        val ratio = maxStep / distance
        return Vec3(
            current.x + dx * ratio,
            current.y + dy * ratio,
            current.z + dz * ratio,
        )
    }
}
