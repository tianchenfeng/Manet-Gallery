package com.librestatic.lightforge
import com.librestatic.lightforge.core.database.Shot
class ManetFoldTest {
    @org.junit.Test fun exactNamesOnly() {
        val a=Shot("v",1,1,1,1,false,displayName="合照.jpg")
        val b=a.copy(mediaStoreId=2,relativePath="another/")
        val other=a.copy(mediaStoreId=3,displayName="合照.png")
        val unknown=a.copy(mediaStoreId=4,displayName=null)
        val blank=a.copy(mediaStoreId=5,displayName="")
        check(foldNames(listOf(a,b,other,unknown,blank))==listOf(a,other,unknown,blank))
        check(foldNames(listOf(b,a))==listOf(b))
    }
}
