package com.librestatic.lightforge
import kotlin.random.Random
class ManetQueueTest {
@org.junit.Test fun previewDoesNotConsume() {
    val q=ManetQueue(4,true,true,random=Random(8))
    repeat(100) {
        val old=q.index
        val target=q.neighbor(true)
        check(q.index==old && target==q.neighbor(true) && old!=target)
        check(q.advance() && q.index==target && q.neighbor(false)==old)
        check(q.back() && q.index==old && q.neighbor(true)==target)
        q.advance()
    }
    val single=ManetQueue(1,false,false)
    check(single.neighbor(true)==null && single.neighbor(false)==null)
}
@org.junit.Test fun dragThresholds() {
    check(!finishPageDrag(80f,0f,1000f,2f))
    check(finishPageDrag(-350f,0f,1000f,2f))
    check(finishPageDrag(64f,1800f,1000f,2f))
    check(!finishPageDrag(-400f,2000f,1000f,2f))
}
 @org.junit.Test fun shuffledAndSequential() {
    for(n in listOf(1,2,3,17,201,10000)) {
        val q=ManetQueue(n,true,true,random=Random(19))
        var end=-1
        repeat(20) {
            check(n==1 || q.index!=end)
            val seen=mutableSetOf<Int>()
            repeat(n) {
                val i=q.index
                check(i in 0 until n && seen.add(i))
                end=i
                check(q.advance())
                val next=q.index
                check(q.back() && q.index==i)
                check(q.advance() && q.index==next)
            }
            check(seen.size==n)
        }
        val seq=ManetQueue(n,false,false)
        repeat(n) { check(seq.index==it); check(seq.advance()==(it<n-1)) }
        println("PASS n=$n, 20 shuffled rounds plus sequential")
    }
}
}
