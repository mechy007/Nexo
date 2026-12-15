package com.nexo.app.testing

/**
 * Asserts that [block] throws an exception of type [T], and returns that exception so
 * the caller can assert on its message.
 *
 * Truth ships no throw-assertion API (`assertThat { ... }.throws<...>()` does not exist),
 * and kotlin-test is not on the unit-test classpath, so the unit tests share this helper.
 *
 * @param block the code expected to throw.
 * @return the thrown exception, already checked against [T].
 */
inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
    try {
        block()
    } catch (t: Throwable) {
        if (t is T) return t
        throw AssertionError(
            "Expected ${T::class.java.name} but ${t::class.java.name} was thrown: ${t.message}",
            t,
        )
    }
    throw AssertionError("Expected ${T::class.java.name} to be thrown, but nothing was thrown")
}
