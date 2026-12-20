package com.librestatic.lightforge.core.ml

import android.content.Context
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.librestatic.lightforge.core.database.DetectedFaceEntity
import com.librestatic.lightforge.core.database.FaceDetectionRunEntity
import com.librestatic.lightforge.core.database.FaceEmbeddingEntity
import com.librestatic.lightforge.core.database.GalleryDatabase
import com.librestatic.lightforge.core.database.MediaItemEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersonClusteringEngineDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: GalleryDatabase

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, GalleryDatabase::class.java).build()
    }

    @After fun tearDown() = database.close()

    @Test fun conservativeClustersAndManualCorrectionsSurviveRecluster() = runBlocking {
        val library = database.libraryDao()
        val person = database.personDao()
        val a = CompactFaceEmbedding.quantize(FloatArray(128) { if (it < 64) 1f else -1f })
        val b = CompactFaceEmbedding.quantize(FloatArray(128) { if (it < 64) -1f else 1f })
        listOf(1L to a, 2L to a, 3L to b).forEach { (id, vector) ->
            library.upsertMedia(listOf(media(id)))
            library.replaceFaceDetection(
                FaceDetectionRunEntity(Volume, id, 1, DetectorVersion, 1, 1),
                listOf(face(id)),
            )
            library.upsertFaceEmbeddings(
                listOf(FaceEmbeddingEntity(Volume, id, 0, DetectorVersion, SFaceLiteRtEmbeddingInference.ModelVersion, vector, 1)),
            )
        }
        val engine = PersonClusteringMlEngine(database, { true }, nowMillis = { 10 })
        assertEquals(MlChunkOutcome.Complete(3), engine.process(null, 10))
        val aCluster = requireNotNull(person.membership(Volume, 1, 0)).clusterId
        assertEquals(aCluster, person.membership(Volume, 2, 0)?.clusterId)
        val bCluster = requireNotNull(person.membership(Volume, 3, 0)).clusterId
        assertNotEquals(aCluster, bCluster)

        val corrections = PersonCorrectionRepository(database, nowMillis = { 20 })
        corrections.rename(aCluster, "Alice")
        corrections.hide(aCluster, true)
        corrections.merge(aCluster, listOf(bCluster))
        assertEquals(aCluster, person.membership(Volume, 3, 0)?.clusterId)
        val splitCluster = corrections.split(aCluster, listOf(FaceIdentityKey(Volume, 3, 0)))
        assertNotEquals(aCluster, splitCluster)
        assertEquals(splitCluster, person.membership(Volume, 3, 0)?.clusterId)

        person.purgeMemberships()
        assertEquals(MlChunkOutcome.Complete(3), engine.process(null, 10))
        assertEquals(aCluster, person.membership(Volume, 1, 0)?.clusterId)
        assertEquals(aCluster, person.membership(Volume, 2, 0)?.clusterId)
        assertEquals(splitCluster, person.membership(Volume, 3, 0)?.clusterId)
        val restored = requireNotNull(person.cluster(aCluster))
        assertEquals("Alice", restored.displayName)
        assertTrue(restored.isHidden)
        assertTrue(restored.isUserEdited)
        assertFalse(requireNotNull(person.cluster(splitCluster)).displayName?.isNotEmpty() == true)
        purgeAllPersonIdentityData(database)
        assertEquals(null, person.cluster(aCluster))
        assertEquals(null, person.cluster(splitCluster))
        assertEquals(0, database.libraryDao().faceEmbeddingCount())
    }

    @Test fun separateSameFrameAndProtectDecisions() = runBlocking {
        val library=database.libraryDao()
        val v=CompactFaceEmbedding.quantize(FloatArray(128) { 1f })
        val model=SFaceLiteRtEmbeddingInference.ModelVersion
        library.upsertMedia(listOf(media(1)))
        library.replaceFaceDetection(FaceDetectionRunEntity(Volume,1,1,DetectorVersion,2,1),
            listOf(face(1),face(1).copy(faceOrdinal=1)))
        library.upsertFaceEmbeddings((0..1).map { FaceEmbeddingEntity(Volume,1,it,DetectorVersion,model,v,1) })
        PersonClusteringMlEngine(database,{true}).process(null,10)
        val dao=database.personDao()
        val a=dao.membership(Volume,1,0)!!.clusterId
        val b=dao.membership(Volume,1,1)!!.clusterId
        assertNotEquals(a,b)
        assertEquals(1,database.manet().intersection(true,listOf(a,b),2,false).first().size)
        assertEquals(1,database.manet().intersection(true,listOf(a),1,false).first().size)
        assertTrue(database.manet().intersection(true,listOf(a),1,true).first().isEmpty())
        assertEquals(1,database.manet().covers(a,true).first().size)
        val refiner=PeopleRefiner(database)
        assertTrue(refiner.suggestions(true).isEmpty())
        val corrections=PersonCorrectionRepository(database)
        corrections.merge(a,listOf(b))
        corrections.rename(a,"Kept")
        refiner.optimize()
        assertEquals("Kept",dao.cluster(a)?.displayName)
        assertEquals(a,dao.membership(Volume,1,1)?.clusterId)
        val split=corrections.split(a,listOf(FaceIdentityKey(Volume,1,1)))
        refiner.optimize()
        assertEquals(split,dao.membership(Volume,1,1)?.clusterId)
        assertTrue(refiner.suggestions(true).isEmpty())
    }

    @Test fun rejectThenRetryOnlyMissingFaces() = runBlocking {
        val library=database.libraryDao()
        val v=CompactFaceEmbedding.quantize(FloatArray(128) { 1f })
        val model=SFaceLiteRtEmbeddingInference.ModelVersion
        val people=database.personDao()
        for(id in 1L..3L) {
            library.upsertMedia(listOf(media(id)))
            library.replaceFaceDetection(FaceDetectionRunEntity(Volume,id,1,DetectorVersion,1,1),listOf(face(id)))
            library.upsertFaceEmbeddings(listOf(FaceEmbeddingEntity(Volume,id,0,DetectorVersion,model,v,1)))
        }
        val engine=PersonClusteringMlEngine(database,{true})
        engine.process(null,10)
        val source=people.membership(Volume,1,0)!!.clusterId
        val repo=PersonCorrectionRepository(database)
        repo.rename(source,"Keep")
        val key=FaceIdentityKey(Volume,2,0)
        repo.reject(key,source)
        assertEquals(0,engine.retryPending())
        assertEquals(1,database.manet().pendingFaces().size)
        assertEquals(null,people.membership(Volume,2,0))
        val other=repo.split(source,listOf(FaceIdentityKey(Volume,3,0)))
        assertEquals(source,repo.sameName("  Keep ")?.clusterId)
        assertTrue(runCatching { repo.rename(other,"Keep") }.isFailure)
        val anchor=people.membership(Volume,1,0)
        assertEquals(1,engine.retryPending())
        assertEquals(other,people.membership(Volume,2,0)?.clusterId)
        assertEquals(anchor,people.membership(Volume,1,0))
        assertEquals("Keep",people.cluster(source)?.displayName)
        assertEquals(0,engine.retryPending())
        assertEquals(0,database.manet().pendingFaces().size)
    }

    @Test fun outsideFrameIsRejected() {
        val face = RawDetectedFace(android.graphics.Rect(300, 300, 480, 480), 0f, 0f, 0f, emptyList())
        assertFalse(FaceQualityFilter.evaluate(face, 250, 250).accepted)
    }

    // Optional, labelled, local-only fixture. No names or embeddings leave this process.
    @Test fun labelledPeople() = runBlocking {
        val fixture = java.io.File(context.cacheDir, "lfw-k90.zip")
        org.junit.Assume.assumeTrue(fixture.isFile)
        val report = java.io.File(context.cacheDir, "pairs.txt")
        report.writeText("")
        java.util.zip.ZipFile(fixture).use { zip ->
            BundledMlKitFaceDetectionInference().use { detector ->
                SFaceLiteRtEmbeddingInference(context).use { model ->
                    for (fold in 0..1) {
                        val samples = mutableListOf<Pair<Int, ByteArray>>()
                        var detected = 0
                        for (n in (fold * 250 until (fold + 1) * 250).shuffled(kotlin.random.Random(48271))) {
                            val entry = zip.getEntry("%03d_%d.jpg".format(java.util.Locale.ROOT, n / 5, n % 5))
                            val bmp = zip.getInputStream(entry).use { requireNotNull(android.graphics.BitmapFactory.decodeStream(it)) }
                            try {
                                val raw = detector.infer(bmp).maxByOrNull { it.boundingBox.width() } ?: continue
                                detected++
                                val quality = FaceQualityFilter.evaluate(raw, bmp.width, bmp.height)
                                if (!quality.accepted) continue
                                val aligned = SFaceAligner.align(bmp, raw, quality.crop)
                                try {
                                    samples += n / 5 to CompactFaceEmbedding.quantize(model.embed(aligned))
                                } finally { aligned.recycle() }
                            } finally { bmp.recycle() }
                        }
                        val library = database.libraryDao()
                        samples.forEachIndexed { i, (_, vector) ->
                            val id = i + 1L
                            library.upsertMedia(listOf(media(id)))
                            library.replaceFaceDetection(FaceDetectionRunEntity(Volume, id, 1, DetectorVersion, 1, 1), listOf(face(id)))
                            library.upsertFaceEmbeddings(listOf(FaceEmbeddingEntity(Volume, id, 0, DetectorVersion,
                                SFaceLiteRtEmbeddingInference.ModelVersion, vector, 1)))
                        }
                        val engine = PersonClusteringMlEngine(database, { true })
                        // A full chunk leaves the final refinement pass pending.
                        assertTrue(engine.process(null, samples.size) is MlChunkOutcome.More)
                        val initial = samples.indices.map { requireNotNull(database.personDao().membership(Volume,it+1L,0)).clusterId }
                        var priorTp=0
                        var priorFp=0
                        for(i in samples.indices) for(j in 0 until i) if(initial[i]==initial[j]) {
                            if(samples[i].first==samples[j].first) priorTp++ else priorFp++
                        }
                        report.appendText("before fold=$fold tp=$priorTp fp=$priorFp\n")
                        PeopleRefiner(database).optimize()
                        val groups = samples.indices.map { requireNotNull(database.personDao().membership(Volume, it + 1L, 0)).clusterId }
                        val mixed = samples.indices.groupBy { groups[it] }.values.count { ids -> ids.map { samples[it].first }.distinct().size > 1 }
                        report.appendText("fold=$fold detected=$detected accepted=${groups.size} clusters=${groups.distinct().size} mixed=$mixed\n")
                        for (threshold in listOf(0f, .36f, .40f, .43f, .47f)) {
                            var tp = 0
                            var fp = 0
                            var fn = 0
                            for (i in samples.indices) for (j in 0 until i) {
                                val same = samples[i].first == samples[j].first
                                val match = if (threshold == 0f) groups[i] == groups[j] else
                                    CompactFaceEmbedding.cosine(samples[i].second, samples[j].second) >= threshold
                                if (match && same) tp++ else if (match) fp++ else if (same) fn++
                            }
                            report.appendText("rule=${if (threshold == 0f) "engine" else threshold} tp=$tp fp=$fp fn=$fn\n")
                        }
                        if (fold == 0) {
                            tearDown()
                            setUp()
                        }
                    }
                }
            }
        }
        Unit
    }


    private fun media(id: Long) = MediaItemEntity(
        volumeName = Volume, mediaStoreId = id,
        mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
        mimeType = "image/jpeg", displayName = "$id.jpg", bucketId = 1,
        bucketDisplayName = "Test", relativePath = "Pictures/Test/",
        dateTakenMillis = id, dateAddedSeconds = id, dateModifiedSeconds = id,
        generationAdded = 1, generationModified = 1, timelineSortMillis = id,
        width = 512, height = 512, durationMillis = 0, sizeBytes = 1,
        orientationDegrees = 0, isFavorite = false, isTrashed = false,
        isAccessible = true, lastSeenScanId = 1,
    )

    private fun face(id: Long) = DetectedFaceEntity(
        Volume, id, 0, DetectorVersion,
        200, 200, 800, 800, 150, 150, 850, 850,
        0f, 0f, 0f, 0.9f, "[]",
    )

    private companion object {
        const val Volume = "external_primary"
        const val DetectorVersion = "detector-v1"
    }
}
