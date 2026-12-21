package com.librestatic.lightforge

import java.io.*

class ManetRouteTest {
    private fun checkBack(vararg path:ManetRoute) {
        var stack=arrayListOf<ManetRoute>()
        path.dropLast(1).forEach {stack=stack.pushRoute(it)}
        val bytes=ByteArrayOutputStream()
        ObjectOutputStream(bytes).use {it.writeObject(stack)}
        @Suppress("UNCHECKED_CAST")
        val restored=ObjectInputStream(ByteArrayInputStream(bytes.toByteArray())).use {it.readObject() as ArrayList<ManetRoute>}
        stack=restored
        for(route in path.dropLast(1).reversed()) {
            val (previous,rest)=requireNotNull(stack.popRoute())
            check(previous==route)
            stack=rest
        }
        check(stack.popRoute()==null)
    }
    @org.junit.Test fun navigationAndRecreation() {
        val home=ManetRoute(0)
        val hub=ManetRoute(5)
        val settings=ManetRoute(6)
        val review=ManetRoute(2,review=true)
        val person=review.copy(person="p",others=listOf("b"),only=true)
        checkBack(home,hub,review,person,person.copy(page=1))
        checkBack(home,hub,ManetRoute(1),ManetRoute(0,"volume","album/"),ManetRoute(7,term="x"),settings)
        checkBack(home,hub,settings,ManetRoute(4))
        checkBack(home,hub,ManetRoute(3),settings,ManetRoute(2),ManetRoute(2,person="@pending"))
        checkBack(home,settings,hub,home,hub)
    }
}
