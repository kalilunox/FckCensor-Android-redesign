package ru.fcensor.android.player

internal fun <T> moveQueueEntry(items: List<T>, from: Int, to: Int): List<T> {
    if (from !in items.indices || to !in items.indices || from == to) return items
    return items.toMutableList().apply { add(to, removeAt(from)) }
}

/** Uses occurrence indices so repeated IDs remain separate queue entries. */
internal fun prioritizeShuffleEntry(order: List<Int>, current: Int, target: Int, atEnd: Boolean): List<Int> {
    if (target !in order || current !in order || current == target) return order
    return order.filterNot { it == target }.toMutableList().apply {
        add(if (atEnd) size else indexOf(current) + 1, target)
    }
}
