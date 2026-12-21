package com.librestatic.lightforge.core.database

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "manet_block", primaryKeys = ["volumeName","path"])
data class ManetBlock(val volumeName: String, val path: String)

@Entity(tableName="manet_allow",primaryKeys=["volumeName","path"])
data class ManetAllow(val volumeName:String,val path:String)

@Entity(tableName="manet_mode")
data class ManetMode(@PrimaryKey val id:Int=1,val whitelist:Boolean=false)

data class FolderRules(val whitelist:Boolean=false,val black:Set<ManetBlock> = emptySet(),
    val white:Set<ManetBlock> = emptySet()) {
    fun modify(items:Set<ManetBlock>,add:Boolean):FolderRules {
        val current=if(whitelist) white else black
        val next=if(add) current+items else current-items
        return if(whitelist) copy(white=next) else copy(black=next)
    }
}

@Entity(tableName = "manet_star", primaryKeys = ["volumeName","mediaStoreId"],
    foreignKeys = [ForeignKey(entity = MediaItemEntity::class,
        parentColumns = ["volumeName","mediaStoreId"], childColumns = ["volumeName","mediaStoreId"],
        onDelete = ForeignKey.CASCADE)])
data class ManetStar(val volumeName: String, val mediaStoreId: Long, val starred: Boolean)

data class CoverFace(@Embedded val face:DetectedFaceEntity,val mediaType:Int,val durationMillis:Long,val generationModified:Long)
data class CoFace(val volumeName:String,val mediaStoreId:Long,val clusterId:String)
data class MediaRef(val volumeName:String,val mediaStoreId:Long)
data class ScanCoverage(val total: Long, val scanned: Long)
data class Shot(val volumeName: String, val mediaStoreId: Long, val mediaType: Int,
    val generationModified: Long, val timelineSortMillis: Long, val starred: Boolean,
    val width:Int=0,val height:Int=0,val relativePath:String?=null,val displayName:String?=null,val sizeBytes:Long=0,val durationMillis:Long=0,val dateTakenMillis:Long?=null)
data class DirectoryRow(val volumeName: String, val path: String, val total: Long, val blocked: Boolean)
data class PersonRow(val clusterId: String, val displayName: String?, val total: Long)
data class FaceRow(val clusterId: String, val faceOrdinal: Int, val displayName: String?)

// Exact MediaStore directories. Children are separate entries in the manager.
private const val WhiteMode = "EXISTS (SELECT 1 FROM manet_mode WHERE id=1 AND whitelist=1)"
private const val FolderIncluded = """(CASE WHEN $WhiteMode THEN
    EXISTS (SELECT 1 FROM manet_allow w WHERE w.volumeName=m.volumeName AND w.path=IFNULL(m.relativePath,''))
    ELSE NOT EXISTS (SELECT 1 FROM manet_block b WHERE b.volumeName=m.volumeName AND b.path=IFNULL(m.relativePath,'')) END)"""
internal const val ManetEligible = "m.isAccessible=1 AND m.isTrashed=0 AND " + FolderIncluded
private const val Visible = ManetEligible + " AND (m.mediaType=1 OR (:video AND m.mediaType=3))"
private const val Star = "COALESCE(s.starred,m.isFavorite)"
private const val People = """ FROM person_memberships p JOIN person_clusters c ON c.clusterId=p.clusterId
        JOIN media_items m ON p.volumeName=m.volumeName AND p.mediaStoreId=m.mediaStoreId """

@Entity(tableName="manet_rejections", primaryKeys=["volumeName","mediaStoreId","faceOrdinal","rejected"],
    foreignKeys=[ForeignKey(entity=DetectedFaceEntity::class,
        parentColumns=["volumeName","mediaStoreId","faceOrdinal"],childColumns=["volumeName","mediaStoreId","faceOrdinal"],
        onDelete=ForeignKey.CASCADE)])
data class FaceRejection(val volumeName:String,val mediaStoreId:Long,val faceOrdinal:Int,val rejected:String)

private const val MissingFace = """ FROM face_embeddings e JOIN media_items m ON m.volumeName=e.volumeName AND m.mediaStoreId=e.mediaStoreId
    WHERE $ManetEligible AND NOT EXISTS (SELECT 1 FROM person_memberships p WHERE p.volumeName=e.volumeName
    AND p.mediaStoreId=e.mediaStoreId AND p.faceOrdinal=e.faceOrdinal) """

data class GroupFace(val volumeName:String,val mediaStoreId:Long,val faceOrdinal:Int,
    val clusterId:String,val mediaType:Int,val quantizedVector:ByteArray,val memberCount:Int)

@Dao
interface ManetDao {
    @Query("SELECT $WhiteMode") fun whiteMode():Flow<Boolean>
    @Query("SELECT $WhiteMode") suspend fun usingWhite():Boolean
    @Query("SELECT * FROM manet_block") suspend fun blackRows():List<ManetBlock>
    @Query("SELECT * FROM manet_allow") suspend fun whiteRows():List<ManetBlock>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun writeMode(mode:ManetMode)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun allow(items:List<ManetAllow>)
    @Query("DELETE FROM manet_block") suspend fun clearBlack()
    @Query("DELETE FROM manet_allow") suspend fun clearWhite()

    @Transaction
    suspend fun readRules()=FolderRules(usingWhite(),blackRows().toSet(),
        whiteRows().map { ManetBlock(it.volumeName,it.path) }.toSet())

    @Transaction
    suspend fun writeRules(rules:FolderRules) {
        clearBlack()
        clearWhite()
        block(rules.black.toList())
        allow(rules.white.map { ManetAllow(it.volumeName,it.path) })
        writeMode(ManetMode(whitelist=rules.whitelist))
    }

    @Query("SELECT COUNT(*) FROM media_items WHERE isAccessible=1 AND isTrashed=0 AND mediaType IN (1,3)")
    fun allMediaCount():Flow<Long>

    @Query("SELECT clusterId,displayName,memberCount AS total FROM person_clusters WHERE displayName IS NOT NULL ORDER BY createdAtMillis,clusterId")
    suspend fun namedGroups():List<PersonRow>

    @Query("""SELECT DISTINCT p.volumeName,p.mediaStoreId,p.clusterId $People WHERE $Visible AND c.isHidden=0
        AND p.clusterId<>:primaryId AND EXISTS(SELECT 1 FROM person_memberships x WHERE x.clusterId=:primaryId
        AND x.volumeName=p.volumeName AND x.mediaStoreId=p.mediaStoreId)""")
    fun companions(video:Boolean,primaryId:String):Flow<List<CoFace>>

    @Query("""SELECT f.*,m.mediaType,m.durationMillis,m.generationModified $People JOIN detected_faces f
        ON f.volumeName=p.volumeName AND f.mediaStoreId=p.mediaStoreId AND f.faceOrdinal=p.faceOrdinal
        WHERE $Visible AND p.clusterId=:cluster AND c.isHidden=0
        ORDER BY m.mediaType,f.qualityScore DESC,m.mediaStoreId,f.faceOrdinal""")
    fun covers(cluster:String,video:Boolean):Flow<List<CoverFace>>
    @Query("""SELECT f.*,m.mediaType,m.durationMillis,m.generationModified FROM detected_faces f JOIN media_items m
        ON m.volumeName=f.volumeName AND m.mediaStoreId=f.mediaStoreId WHERE $ManetEligible AND f.volumeName=:volume
        AND f.mediaStoreId=:id AND f.faceOrdinal=:ordinal""")
    suspend fun faceAt(volume:String,id:Long,ordinal:Int):CoverFace?
    @Query("UPDATE person_clusters SET isUserEdited=1 WHERE clusterId=:cluster")
    suspend fun protectCover(cluster:String)

    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun reject(row:FaceRejection)
    @Query("SELECT rejected FROM manet_rejections WHERE volumeName=:v AND mediaStoreId=:id AND faceOrdinal=:n")
    suspend fun exclusions(v:String,id:Long,n:Int):List<String>
    @Query("UPDATE OR REPLACE manet_rejections SET rejected=:target WHERE rejected=:source")
    suspend fun redirect(source:String,target:String)
    @Query("DELETE FROM person_memberships WHERE volumeName=:v AND mediaStoreId=:id AND faceOrdinal=:n AND clusterId=:source")
    suspend fun detach(v:String,id:Long,n:Int,source:String):Int
    @Query("DELETE FROM person_face_overrides WHERE volumeName=:v AND mediaStoreId=:id AND faceOrdinal=:n")
    suspend fun clearPin(v:String,id:Long,n:Int)
    @Query("""DELETE FROM person_constraints WHERE (leftVolumeName=:v AND leftMediaStoreId=:id AND leftFaceOrdinal=:n)
        OR (rightVolumeName=:v AND rightMediaStoreId=:id AND rightFaceOrdinal=:n)""")
    suspend fun clearLinks(v:String,id:Long,n:Int)
    @Query("SELECT e.* $MissingFace ORDER BY e.volumeName,e.mediaStoreId,e.faceOrdinal")
    suspend fun pendingFaces():List<FaceEmbeddingEntity>
    @Query("SELECT COUNT(*) $MissingFace AND (:video OR m.mediaType=1)")
    fun pendingCount(video:Boolean):Flow<Long>
    @Query("""SELECT DISTINCT m.volumeName,m.mediaStoreId FROM media_items m JOIN person_memberships p
        ON p.volumeName=m.volumeName AND p.mediaStoreId=m.mediaStoreId WHERE $Visible AND p.clusterId IN (:ids)
        GROUP BY m.volumeName,m.mediaStoreId HAVING COUNT(DISTINCT p.clusterId)=:needed
        AND (:only=0 OR (NOT EXISTS (SELECT 1 FROM person_memberships x WHERE x.volumeName=m.volumeName
            AND x.mediaStoreId=m.mediaStoreId AND x.clusterId NOT IN (:ids))
            AND NOT EXISTS (SELECT 1 FROM detected_faces f WHERE f.volumeName=m.volumeName AND f.mediaStoreId=m.mediaStoreId
            AND NOT EXISTS (SELECT 1 FROM person_memberships y WHERE y.volumeName=f.volumeName AND y.mediaStoreId=f.mediaStoreId AND y.faceOrdinal=f.faceOrdinal))))""")
    fun intersection(video:Boolean,ids:List<String>,needed:Int,only:Boolean):Flow<List<MediaRef>>

    @Query("""SELECT p.volumeName,p.mediaStoreId,p.faceOrdinal,p.clusterId,m.mediaType,e.quantizedVector,c.memberCount
        $People JOIN face_embeddings e ON e.volumeName=p.volumeName AND e.mediaStoreId=p.mediaStoreId AND e.faceOrdinal=p.faceOrdinal
        WHERE $Visible AND c.isHidden=0 AND c.displayName IS NULL AND c.isUserEdited=0 AND p.assignmentSource='AUTO'
        AND NOT EXISTS (SELECT 1 FROM manet_rejections r WHERE r.rejected=p.clusterId OR
            (r.volumeName=p.volumeName AND r.mediaStoreId=p.mediaStoreId AND r.faceOrdinal=p.faceOrdinal))
        AND NOT EXISTS (SELECT 1 FROM person_face_overrides o WHERE o.volumeName=p.volumeName AND o.mediaStoreId=p.mediaStoreId AND o.faceOrdinal=p.faceOrdinal)
        AND NOT EXISTS (SELECT 1 FROM person_constraints k WHERE
          (k.leftVolumeName=p.volumeName AND k.leftMediaStoreId=p.mediaStoreId AND k.leftFaceOrdinal=p.faceOrdinal)
          OR (k.rightVolumeName=p.volumeName AND k.rightMediaStoreId=p.mediaStoreId AND k.rightFaceOrdinal=p.faceOrdinal))
        ORDER BY p.clusterId,p.volumeName,p.mediaStoreId,p.faceOrdinal""")
    suspend fun automaticFaces(video:Boolean): List<GroupFace>

    @Query("""SELECT clusterId FROM person_memberships p JOIN media_items m USING(volumeName,mediaStoreId)
        WHERE p.volumeName=:volume AND p.mediaStoreId=:id AND p.faceOrdinal<>:ordinal
        AND (m.mediaType=1 OR p.faceOrdinal/100=:ordinal/100)""")
    suspend fun sameFrameGroups(volume:String,id:Long,ordinal:Int): List<String>

    @Query("""UPDATE person_memberships SET clusterId=:target,similarity=:score
        WHERE volumeName=:volume AND mediaStoreId=:id AND faceOrdinal=:ordinal AND assignmentSource='AUTO' AND clusterId=:source""")
    suspend fun moveAuto(volume:String,id:Long,ordinal:Int,source:String,target:String,score:Float):Int

    // Count actual committed rows. Worker batch totals may omit work interrupted by a pause.
    @Query("SELECT COUNT(*) AS total, COUNT(r.mediaStoreId) AS scanned FROM media_items m " +
        "LEFT JOIN face_detection_runs r ON r.volumeName=m.volumeName AND r.mediaStoreId=m.mediaStoreId " +
        "AND r.generationModified=m.generationModified AND r.modelVersion=:version " +
        "WHERE m.mediaType IN (1,3) AND " + ManetEligible)
    suspend fun scanCoverage(version: String): ScanCoverage

    @Query("""SELECT m.volumeName,m.mediaStoreId,m.mediaType,m.generationModified,m.timelineSortMillis,
        m.width,m.height,m.relativePath,m.displayName,m.sizeBytes,m.durationMillis,m.dateTakenMillis,$Star AS starred FROM media_items m LEFT JOIN manet_star s
        ON m.volumeName=s.volumeName AND m.mediaStoreId=s.mediaStoreId
        WHERE $Visible AND (:favorites=0 OR $Star=1)
        AND (:volume IS NULL OR (m.volumeName=:volume AND IFNULL(m.relativePath,'')=:folder))
        AND (:person IS NULL OR (:person='@pending' AND EXISTS(SELECT 1 FROM face_embeddings u WHERE u.volumeName=m.volumeName AND u.mediaStoreId=m.mediaStoreId
            AND NOT EXISTS(SELECT 1 FROM person_memberships z WHERE z.volumeName=u.volumeName AND z.mediaStoreId=u.mediaStoreId AND z.faceOrdinal=u.faceOrdinal)))
        OR EXISTS(SELECT 1 FROM person_memberships p WHERE p.volumeName=m.volumeName
        AND p.mediaStoreId=m.mediaStoreId AND p.clusterId=:person))
        AND (:term='' OR instr(lower(IFNULL(m.displayName,'')||' '||IFNULL(m.relativePath,'')),lower(:term))>0
        OR EXISTS(SELECT 1 FROM person_memberships p JOIN person_clusters c ON c.clusterId=p.clusterId
            WHERE p.volumeName=m.volumeName AND p.mediaStoreId=m.mediaStoreId AND instr(lower(c.displayName),lower(:term))>0))
        ORDER BY m.timelineSortMillis DESC,m.volumeName,m.mediaStoreId DESC""")
    fun shots(video: Boolean, favorites: Boolean, volume: String?, folder: String?, person: String?, term: String): Flow<List<Shot>>

    @Query("""SELECT m.volumeName,IFNULL(m.relativePath,'') AS path,COUNT(*) AS total,
        NOT $FolderIncluded AS blocked FROM media_items m
        WHERE m.isAccessible=1 AND m.isTrashed=0 AND m.mediaType IN (1,3)
        AND (:manage OR :video OR m.mediaType=1) AND (:manage OR $FolderIncluded)
        GROUP BY m.volumeName,IFNULL(m.relativePath,'')
        UNION ALL SELECT saved.volumeName,saved.path,0,NOT $WhiteMode FROM
        (SELECT volumeName,path FROM manet_block WHERE NOT $WhiteMode
         UNION ALL SELECT volumeName,path FROM manet_allow WHERE $WhiteMode) saved
        WHERE :manage AND NOT EXISTS (SELECT 1 FROM media_items m WHERE m.volumeName=saved.volumeName
        AND IFNULL(m.relativePath,'')=saved.path AND m.isAccessible=1 AND m.isTrashed=0 AND m.mediaType IN (1,3))
        ORDER BY total DESC, path ASC""")
    fun directories(video: Boolean, manage: Boolean): Flow<List<DirectoryRow>>

    @Query("""SELECT c.clusterId,c.displayName,COUNT(DISTINCT m.rowid) AS total $People
        WHERE $Visible AND c.isHidden=0 GROUP BY c.clusterId ORDER BY total DESC""")
    fun people(video: Boolean): Flow<List<PersonRow>>

    @Query("""SELECT c.clusterId,p.faceOrdinal,c.displayName $People WHERE $ManetEligible
        AND m.volumeName=:volume AND m.mediaStoreId=:id
        UNION ALL SELECT '@pending',e.faceOrdinal,'待归类' $MissingFace AND e.volumeName=:volume AND e.mediaStoreId=:id ORDER BY 2""")
    fun faces(volume: String,id: Long): Flow<List<FaceRow>>

    @Query("""SELECT p.volumeName,p.mediaStoreId,p.faceOrdinal $People
        WHERE $Visible AND p.clusterId=:cluster AND c.isHidden=0""")
    suspend fun selectedFaces(cluster:String,video:Boolean):List<SelectedFace>

    @Insert(onConflict=OnConflictStrategy.REPLACE)
    suspend fun starMany(entries:List<ManetStar>)

    @Query("SELECT f.* FROM detected_faces f JOIN person_memberships p ON p.volumeName=f.volumeName " +
        "AND p.mediaStoreId=f.mediaStoreId AND p.faceOrdinal=f.faceOrdinal JOIN media_items m " +
        "ON m.volumeName=f.volumeName AND m.mediaStoreId=f.mediaStoreId WHERE " + ManetEligible +
        " AND m.mediaType=1 AND p.clusterId=:cluster ORDER BY p.similarity DESC LIMIT 1")
    suspend fun portrait(cluster: String): DetectedFaceEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM media_items m WHERE $ManetEligible AND m.volumeName=:volume AND m.mediaStoreId=:id AND m.generationModified=:generation)")
    suspend fun eligible(volume: String,id: Long,generation: Long): Boolean

    @Query("SELECT $Star FROM media_items m LEFT JOIN manet_star s ON s.volumeName=m.volumeName AND s.mediaStoreId=m.mediaStoreId WHERE m.volumeName=:volume AND m.mediaStoreId=:id")
    fun starred(volume: String,id: Long): Flow<Boolean>

    @Query("DELETE FROM detected_faces WHERE volumeName=:volume AND mediaStoreId=:id AND faceOrdinal=:ordinal")
    suspend fun dropSample(volume: String,id: Long,ordinal: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun star(star: ManetStar)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun block(items: List<ManetBlock>)
    @Delete suspend fun restore(items: List<ManetBlock>)
}

data class SelectedFace(val volumeName:String,val mediaStoreId:Long,val faceOrdinal:Int)
