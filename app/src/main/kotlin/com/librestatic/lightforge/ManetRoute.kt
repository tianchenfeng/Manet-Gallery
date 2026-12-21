package com.librestatic.lightforge

/** Navigation data only. Never put media lists, bitmaps or callbacks in saved state. */
internal data class ManetRoute(
    val page:Int,
    val volume:String?=null,
    val path:String?=null,
    val person:String?=null,
    val term:String="",
    val others:List<String> = emptyList(),
    val only:Boolean=false,
    val review:Boolean=false,
):java.io.Serializable

internal fun List<ManetRoute>.pushRoute(route:ManetRoute)=ArrayList(this+route)
internal fun List<ManetRoute>.popRoute():Pair<ManetRoute,ArrayList<ManetRoute>>? =
    lastOrNull()?.let { it to ArrayList(dropLast(1)) }
