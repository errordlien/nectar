package app.nectar.core.matrix.util

/**
 * One change to an observable list, in the shape the Rust SDK reports them
 * (eyeball-im `VectorDiff`). Both the room list and the timeline stream these,
 * so they share one implementation that's easy to unit test without the FFI.
 */
sealed interface ListDiff<out T> {
    data class Append<T>(val values: List<T>) : ListDiff<T>
    data object Clear : ListDiff<Nothing>
    data class PushFront<T>(val value: T) : ListDiff<T>
    data class PushBack<T>(val value: T) : ListDiff<T>
    data object PopFront : ListDiff<Nothing>
    data object PopBack : ListDiff<Nothing>
    data class Insert<T>(val index: Int, val value: T) : ListDiff<T>
    data class Set<T>(val index: Int, val value: T) : ListDiff<T>
    data class Remove(val index: Int) : ListDiff<Nothing>
    data class Truncate(val length: Int) : ListDiff<Nothing>
    data class Reset<T>(val values: List<T>) : ListDiff<T>
}

/** Applies [diff] in place. */
fun <T> MutableList<T>.apply(diff: ListDiff<T>) {
    when (diff) {
        is ListDiff.Append -> addAll(diff.values)
        ListDiff.Clear -> clear()
        is ListDiff.PushFront -> add(0, diff.value)
        is ListDiff.PushBack -> add(diff.value)
        ListDiff.PopFront -> if (isNotEmpty()) removeAt(0)
        ListDiff.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
        is ListDiff.Insert -> add(diff.index, diff.value)
        is ListDiff.Set -> set(diff.index, diff.value)
        is ListDiff.Remove -> removeAt(diff.index)
        is ListDiff.Truncate -> if (diff.length < size) subList(diff.length, size).clear()
        is ListDiff.Reset -> {
            clear()
            addAll(diff.values)
        }
    }
}

/** Maps the payload of a diff, keeping its shape. */
inline fun <T, R> ListDiff<T>.map(transform: (T) -> R): ListDiff<R> = when (this) {
    is ListDiff.Append -> ListDiff.Append(values.map(transform))
    ListDiff.Clear -> ListDiff.Clear
    is ListDiff.PushFront -> ListDiff.PushFront(transform(value))
    is ListDiff.PushBack -> ListDiff.PushBack(transform(value))
    ListDiff.PopFront -> ListDiff.PopFront
    ListDiff.PopBack -> ListDiff.PopBack
    is ListDiff.Insert -> ListDiff.Insert(index, transform(value))
    is ListDiff.Set -> ListDiff.Set(index, transform(value))
    is ListDiff.Remove -> this
    is ListDiff.Truncate -> this
    is ListDiff.Reset -> ListDiff.Reset(values.map(transform))
}
