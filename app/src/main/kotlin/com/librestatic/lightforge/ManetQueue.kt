package com.librestatic.lightforge

import kotlin.random.Random

/** Index the immutable session snapshot. Going back retraces the actual shuffle. */
internal class ManetQueue(
    private val size: Int, private val shuffle: Boolean, private val repeat: Boolean,
    start: Int = 0, private val random: Random = Random.Default,
) {
    init { require(start in 0 until size) }
    private fun round() = IntArray(size) { it }.apply { if (shuffle) shuffle(random) }
    private var order = round()
    private var position = if (shuffle) 0 else start
    private var prior: IntArray? = null
    private var future: IntArray? = null
    val index get() = order[position]
    fun advance(): Boolean {
        if (position < size - 1) { position++; return true }
        if (!repeat) return false
        prior = order
        order = future ?: round().also {
            if (shuffle && size > 1 && it[0] == index) {
                val other = random.nextInt(1, size)
                it[0] = it[other]
                it[other] = index
            }
        }
        future = null
        position = 0
        return true
    }
    fun back(): Boolean {
        if (position > 0) { position--; return true }
        val previous = prior ?: return false
        future = order
        order = previous
        prior = null
        position = size - 1
        return true
    }
}
