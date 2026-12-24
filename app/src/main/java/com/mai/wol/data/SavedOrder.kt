package com.mai.wol.data

/** The order the user dragged items into, kept as a list of ids in the preferences. */
object SavedOrder {
    const val DEVICES = "device_order"
    const val SCHEDULES = "schedule_order"

    fun parse(stored: String?): List<Long> = stored.orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    fun format(ids: List<Long>): String = ids.joinToString(",")

    /** Items without a saved place keep their own order, before or after the others. */
    fun <T> sort(items: List<T>, order: List<Long>, newFirst: Boolean = false, id: (T) -> Long): List<T> {
        if (order.isEmpty()) return items
        val places = order.withIndex().associate { (index, value) -> value to index }
        return items.sortedBy { places[id(it)] ?: if (newFirst) -1 else Int.MAX_VALUE }
    }

    /** Puts [part] into [all] in its new order. Everything else stays where it is. */
    fun merge(all: List<Long>, part: List<Long>): List<Long> {
        val moving = part.toSet()
        val next = part.iterator()
        return all.map { if (it in moving) next.next() else it }
    }
}
