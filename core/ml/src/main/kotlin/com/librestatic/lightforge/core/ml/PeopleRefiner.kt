package com.librestatic.lightforge.core.ml

import androidx.room.withTransaction
import com.librestatic.lightforge.core.database.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.util.UUID

data class PersonSuggestion(val first:String, val second:String, val score:Float)
data class Refinement(val separated:Int, val joined:Int)

class PeopleRefiner(private val db: GalleryDatabase) {
    private val dao = db.manet()
    private val people = db.personDao()
    private val corrections = PersonCorrectionRepository(db)
    private data class Frame(val volume:String,val id:Long,val slot:Int)
    private fun GroupFace.frame() = Frame(volumeName,mediaStoreId,if(mediaType==1) 0 else faceOrdinal/100)
    private class Group(val faces:List<GroupFace>) {
        val id = faces.first().clusterId
        val center = CompactFaceEmbedding.quantize(FloatArray(CompactFaceEmbedding.Dimensions) { i ->
            faces.sumOf { it.quantizedVector[i].toInt() }.toFloat()
        })
    }

    // A partial group can have hidden, blocked, constrained or manually pinned members.
    private suspend fun groups(video:Boolean) = dao.automaticFaces(video).groupBy { it.clusterId }
        .values.filter { it.size == it.first().memberCount }.map { Group(it) }

    private suspend fun move(face:GroupFace, target:String, score:Float) {
        check(dao.moveAuto(face.volumeName,face.mediaStoreId,face.faceOrdinal,face.clusterId,target,score)==1)
    }

    suspend fun optimize(highRecall:Boolean=false):Refinement = withContext(Dispatchers.Default) {
        var total=Refinement(0,0)
        repeat(if(highRecall) 6 else 3) {
            val pass=refinePass(highRecall)
            total=Refinement(total.separated+pass.separated,total.joined+pass.joined)
            if(pass.joined==0) return@withContext total
        }
        total
    }

    private suspend fun refinePass(highRecall:Boolean):Refinement = db.withTransaction {
        var separated=0
        for (group in groups(true)) {
            val seen=hashSetOf<Frame>()
            // Keep the strongest exemplar for each frame in its current cluster.
            val extras=group.faces.sortedByDescending { CompactFaceEmbedding.cosine(group.center,it.quantizedVector) }
                .filterNot { seen.add(it.frame()) }
            if(extras.isEmpty()) continue
            val source=requireNotNull(people.cluster(group.id))
            for(face in extras) {
                val id=UUID.randomUUID().toString()
                people.upsertCluster(source.copy(clusterId=id,centroidVector=face.quantizedVector,memberCount=1))
                move(face,id,1f)
                corrections.rebuildCluster(id)
                separated++
            }
            corrections.rebuildCluster(group.id)
        }
        var joined=0
        // Only reciprocal, unambiguous matches. Never chain a new match in this pass.
        val groups=groups(true)
        val byId=groups.associateBy { it.id }
        val best=mutableMapOf<String,PersonSuggestion>()
        val runner=mutableMapOf<String,Float>()
        val strong=mutableSetOf<PersonSuggestion>()
        fun consider(id:String, pair:PersonSuggestion) {
            val old=best[id]
            if(old==null || pair.score>old.score) {
                if(old!=null) runner[id]=old.score
                best[id]=pair
            } else runner[id]=maxOf(runner[id] ?: 0f,pair.score)
        }
        pairs(groups) { p, minimum, maximum ->
            if(highRecall && p.score>=.555f && maximum>=.535f) {
                val a=byId.getValue(p.first)
                val b=byId.getValue(p.second)
                if(recallSupport(p.score,a.faces.size,b.faces.size) { x,y ->
                    CompactFaceEmbedding.cosine(a.faces[x].quantizedVector,b.faces[y].quantizedVector)
                }) {
                    strong.add(p)
                    consider(p.first,p)
                    consider(p.second,p)
                }
            } else if(!highRecall && ((minimum>=.30f && maximum>=.50f) || (p.score>=.55f && minimum>=.23f && maximum>=.56f))) {
                if(p.score>=.68f && minimum>=.36f && maximum>=.64f) strong.add(p)
                consider(p.first,p)
                consider(p.second,p)
            }
        }
        for(pair in best.values.distinct()) {
            if(pair.score<.49f || listOf(pair.first,pair.second).any {
                best[it]!=pair || (pair !in strong && pair.score-(runner[it] ?: 0f)<.035f)
            }) continue
            val a=byId.getValue(pair.first)
            val b=byId.getValue(pair.second)
            // Two established groups need broad cross-group support, not a single lookalike.
            if(!highRecall && a.faces.size>1 && b.faces.size>1) {
                val supported=a.faces.sumOf { x -> b.faces.count { y ->
                    CompactFaceEmbedding.cosine(x.quantizedVector,y.quantizedVector)>=.47f
                } }
                if(pair.score<.53f || supported*2<a.faces.size*b.faces.size) continue
            }
            if(!highRecall && minOf(a.faces.size,b.faces.size)==1) {
                val samples=if(a.faces.size==1) b.faces else a.faces
                val single=if(a.faces.size==1) a.faces.first() else b.faces.first()
                val similarities=samples.map { CompactFaceEmbedding.cosine(single.quantizedVector,it.quantizedVector) }
                if(similarities.min()<.30f && matchEvidence(pair.score,similarities)==null) continue
            }
            val (target,source)=if(a.faces.size>=b.faces.size) a to b else b to a
            for(face in source.faces) move(face,target.id,CompactFaceEmbedding.cosine(target.center,face.quantizedVector))
            check(people.deleteCluster(source.id)==1)
            corrections.rebuildCluster(target.id)
            joined++
        }
        Refinement(separated,joined)
    }

    private suspend fun pairs(groups:List<Group>, accept:(PersonSuggestion,Float,Float)->Unit) {
        val frames=groups.map { group -> group.faces.mapTo(hashSetOf()) { it.frame() } }
        for(i in groups.indices) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val a=groups[i]
            for(j in 0 until i) {
                val b=groups[j]
                val score=CompactFaceEmbedding.cosine(a.center,b.center)
                if(score<.41f || frames[i].any { it in frames[j] }) continue
                var minimum=1f
                var maximum=-1f
                for(x in a.faces) for(y in b.faces) {
                    val sim=CompactFaceEmbedding.cosine(x.quantizedVector,y.quantizedVector)
                    minimum=minOf(minimum,sim)
                    maximum=maxOf(maximum,sim)
                }
                if(minimum>=.18f) accept(PersonSuggestion(a.id,b.id,score),minimum,maximum)
            }
        }
    }

    suspend fun suggestions(video:Boolean) = withContext(Dispatchers.Default) {
        val candidates=mutableListOf<PersonSuggestion>()
        pairs(groups(video)) { p,minimum,maximum ->
            if(p.score>=.55f && minimum>=.25f && maximum>=.54f) candidates.add(p)
        }
        shortlist(candidates)
    }

    suspend fun different(pair:PersonSuggestion) = corrections.different(pair.first,pair.second)

    suspend fun confirm(pair:PersonSuggestion,video:Boolean) = db.withTransaction {
        val current=groups(video).filter { it.id==pair.first || it.id==pair.second }
        var valid=false
        pairs(current) { p,_,_ -> valid=p==pair }
        check(valid)
        corrections.merge(pair.first,listOf(pair.second))
    }
}

// Allow one weaker pose only when several independent comparisons support the match.
internal fun matchEvidence(center:Float,samples:List<Float>):Float? {
    val min=samples.minOrNull() ?: center
    if(center<.47f) return null
    if(min>=.47f) return minOf(center,min)
    if(samples.size<4 || center<.55f || min<.25f || samples.count {it>=.47f}<samples.size-1) return null
    return minOf(center,samples.sorted()[samples.size/2])-.035f
}

// A review round contains independent pairs. Never reuse a group in the same round.
internal fun shortlist(candidates:List<PersonSuggestion>):List<PersonSuggestion> {
    val used=hashSetOf<String>()
    return candidates.sortedByDescending { it.score }.asSequence().filter {
        if(it.first in used || it.second in used) false else {
            used.add(it.first)
            used.add(it.second)
            true
        }
    }.take(20).toList()
}

// Compare each pose to its nearest counterpart on the other side. Require support
// in both directions, with a higher bar for merging two established identities.
internal inline fun recallSupport(center:Float,n:Int,m:Int,score:(Int,Int)->Float):Boolean {
    val large=minOf(n,m)>=12
    if(n<1 || m<1 || center<(if(large) .62f else .555f)) return false
    val left=FloatArray(n){-1f}
    val right=FloatArray(m){-1f}
    var sum=0.0
    for(i in 0 until n) for(j in 0 until m) {
        val sim=score(i,j)
        if(sim<.18f) return false
        sum+=sim
        left[i]=maxOf(left[i],sim)
        right[j]=maxOf(right[j],sim)
    }
    val cutoff=if(large) .50f else .455f
    return sum/(n.toDouble()*m)>=.375 &&
        left.count {it>=cutoff}*3>=n*2 && right.count {it>=cutoff}*3>=m*2
}
