package com.librestatic.lightforge.core.ml
class ManetEvidenceTest {
    @org.junit.Test fun recallNeedsTwoSidedSupport() {
        check(recallSupport(.60f,3,3){i,j->if(i==j) .64f else .30f})
        check(!recallSupport(.60f,3,3){i,_->if(i==0) .8f else .34f})
        check(!recallSupport(.60f,3,3){i,j->if(i+j==0) .12f else .70f})
        check(!recallSupport(.60f,15,15){_,_->.55f})
        check(!recallSupport(.52f,2,2){_,_->.52f})
    }
    @org.junit.Test fun oneAppearancePerRound() {
        val pairs=listOf(PersonSuggestion("b","c",.57f),PersonSuggestion("a","b",.71f))+
            (1..40).map { PersonSuggestion("x$it","y$it",.60f) }
        val queue=shortlist(pairs)
        check(queue.size==20 && queue.first().first=="a")
        check(queue.flatMap {listOf(it.first,it.second)}.distinct().size==40)
    }
    @org.junit.Test fun multipleReferencesRequired() {
        check(matchEvidence(.60f,listOf(.55f,.58f,.59f,.37f))!=null)
        check(matchEvidence(.60f,listOf(.55f,.37f))==null)
        check(matchEvidence(.60f,listOf(.55f,.57f,.32f,.39f))==null)
        check(matchEvidence(.60f,listOf(.55f,.58f,.59f,.12f))==null)
        check(matchEvidence(.50f,listOf(.55f,.58f,.59f,.37f))==null)
        check(matchEvidence(.48f,listOf(.51f))==.48f)
    }
}
