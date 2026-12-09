package bayern.kickner.dirl

/**
 * The outcome of an operation whose failure is expected and part of the API, for example a wrong passphrase. Either
 * [Success] with a value of type [T] or [Failure] with a value of type [V] that says what went wrong. Exceptions stay
 * for what nobody expects.
 */
sealed class ResultOf2<out T, out V> {
    /** The operation worked and produced [value]. */
    data class Success<out E>(val value: E) : ResultOf2<E, Nothing>()

    /** The operation failed for the reason in [value]. */
    data class Failure<out Q>(val value: Q) : ResultOf2<Nothing, Q>()

    /** The value of a [Success], `null` for a [Failure]. */
    fun getOrNull(): T? = (this as? Success)?.value

    /** True for a [Success]. */
    val isSuccess: Boolean get() = this is Success

    /** True for a [Failure]. */
    val isFailure: Boolean get() = this is Failure
}
