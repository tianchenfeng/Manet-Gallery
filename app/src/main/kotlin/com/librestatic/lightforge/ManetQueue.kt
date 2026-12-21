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
    // Prepare a wrap once so cancelling or reversing a drag never reshuffles the preview.
    fun neighbor(next:Boolean):Int? {
        if(!next) return if(position>0) order[position-1] else prior?.last()
        if(position<size-1) return order[position+1]
        if(!repeat) return null
        if(future==null) future=round().also {
            if(shuffle && size>1 && it[0]==index) {
                val other=random.nextInt(1,size)
                it[0]=it[other]
                it[other]=index
            }
        }
        return future!!.first()
    }
    fun advance(): Boolean {
        if (position < size - 1) { position++; return true }
        neighbor(true) ?: return false
        prior = order
        order = requireNotNull(future)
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

internal fun finishPageDrag(offset:Float,velocity:Float,width:Float,density:Float):Boolean {
    if(width<=0f || offset==0f) return false
    val speed=velocity*kotlin.math.sign(offset)
    if(speed < -650f*density) return false
    val distance=kotlin.math.abs(offset)
    return distance>=width*.28f || (distance>=12f*density && speed>=650f*density)
}
