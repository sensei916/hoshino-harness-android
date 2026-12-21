package app.hoshino.harness.core

import java.util.RandomAccess

/**
 * Immutable list with an immutable, flat history and a replaceable *snapshot* of its last item.
 * A new token can share all history with every previous frame. Changing a historical item
 * deliberately breaks the shared prefix, so consumers never infer identity from a count or key.
 * Never store another TailSnapshot as [prefix]: doing so would retain old tails or build a chain.
 */
internal class TailSnapshot<T>(val prefix: List<T>, val tail: T) : AbstractList<T>(), RandomAccess {
    override val size: Int get() = prefix.size + 1
    override fun get(index: Int): T = if (index == prefix.size) tail else prefix[index]

    // StateFlow and Compose remember both compare list contents. Their equality checks must not
    // undo sharing by walking all the way through identical history to find the changed last row.
    override fun equals(other: Any?): Boolean = when {
        this === other -> true
        other is TailSnapshot<*> && prefix === other.prefix -> tail == other.tail
        else -> super.equals(other)
    }

    override fun hashCode(): Int = 31 * prefix.hashCode() + (tail?.hashCode() ?: 0)
}

/** Copy history once on a real new turn, not once per generated chunk. */
internal fun <T> List<T>.addingTail(item: T): TailSnapshot<T> = TailSnapshot(toList(), item)

internal fun <T> List<T>.replacingTail(item: T): TailSnapshot<T> =
    TailSnapshot(if (this is TailSnapshot<T>) prefix else dropLast(1), item)
