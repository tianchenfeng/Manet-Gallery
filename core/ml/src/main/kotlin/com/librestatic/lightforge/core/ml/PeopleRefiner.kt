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

    suspend fun optimize():Refinement = db.withTransaction {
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
        fun consider(id:String, pair:PersonSuggestion) {
            val old=best[id]
            if(old==null || pair.score>old.score) {
                if(old!=null) runner[id]=old.score
                best[id]=pair
            } else runner[id]=maxOf(runner[id] ?: 0f,pair.score)
        }
        pairs(groups) { p, minimum, maximum ->
            if(minimum>=.30f && maximum>=.50f) {
                consider(p.first,p)
                consider(p.second,p)
            }
        }
        for(pair in best.values.distinct()) {
            if(pair.score<.49f || listOf(pair.first,pair.second).any {
                best[it]!=pair || pair.score-(runner[it] ?: 0f)<.035f
            }) continue
            val a=byId.getValue(pair.first)
            val b=byId.getValue(pair.second)
            // Two established groups need broad cross-group support, not a single lookalike.
            if(a.faces.size>1 && b.faces.size>1) {
                val supported=a.faces.sumOf { x -> b.faces.count { y ->
                    CompactFaceEmbedding.cosine(x.quantizedVector,y.quantizedVector)>=.47f
                } }
                if(pair.score<.53f || supported*2<a.faces.size*b.faces.size) continue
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
        val list=mutableListOf<PersonSuggestion>()
        pairs(groups(video)) { p,_,_ -> list.add(p) }
        list.sortedByDescending { it.score }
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
