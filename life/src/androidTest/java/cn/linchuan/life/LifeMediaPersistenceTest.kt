package cn.linchuan.life

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

@RunWith(AndroidJUnit4::class)
class LifeMediaPersistenceTest {
    @Test fun shippedVersionSixSchemaMigratesWithoutRewritingUnknownRunHistory() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "life-media-v6-migration.db"
        context.deleteDatabase(name)
        val schema = Json.parseToJsonElement(instrumentation.context.assets.open("cn.linchuan.life.LifeDatabase/6.json")
            .bufferedReader().use { it.readText() }).jsonObject.getValue("database").jsonObject
        val old = context.openOrCreateDatabase(name, 0, null)
        schema.getValue("entities").jsonArray.forEach { item ->
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            old.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray.orEmpty().forEach { index ->
                old.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema.getValue("setupQueries").jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
        old.execSQL("INSERT INTO life_state(roleId,payload) VALUES('r','{\"roleId\":\"r\"}')")
        old.execSQL("INSERT INTO life_run(id,roleId,day,mode,epoch,configVersion,reservedTokens,status) VALUES('legacy','r','day','FAST_DAY',0,0,4600,'RESERVED')")
        old.version = 6
        old.close()
        val db = LifeDatabase.open(context, name)
        try {
            val run = db.dao().run("legacy")!!
            assertEquals(4600, run.reservedTokens)
            assertEquals(0L, run.createdAt)
            assertNull(run.httpStatus)
            assertNull(run.reasoningLevel)
            assertNull(run.actualTokens)
            assertTrue(db.worldDao().worlds().isEmpty())
            assertEquals("AUTO", LifeRepository(db).states.first().single().configuration.fastReasoningLevel)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val config=LifeMediaConfiguration(enabled=true,probabilities=mapOf("EXHIBITION" to 100))
    private fun state()=LifeState("role",enabled=true,configuration=LifeConfiguration(media=config,zoneId="UTC"),events=listOf(
        LifeEvent("event","role","兴趣活动",1000,2000,photoCategory="EXHIBITION",outcome=HiddenOutcome(1,OutcomeLevel.VERY_BAD,"hidden",0))))
    @Test fun candidatesSurviveReopenAndOnlyCompletedEventCanFetchOnce() = runBlocking {
        val file=File(context.cacheDir,"life-media-reopen.db");file.delete()
        var db=LifeDatabase.open(context,file.absolutePath)
        try {
            LifeRepository(db).change("role") { state() }
            val media=LifeMediaRepository(db)
            val first=media.candidates(state(),state().events,42,0).single()
            media.submit(state(),"run",42,listOf(LifePhotoDecision(eventId="event",keep=true,query="public museum",caption="展览参考")),emptyList(),"FAST_DAY",0)
            assertNull(media.claimPhoto(first.id,1500))
            assertTrue(media.visiblePhotos("role").first().isEmpty())
            db.close();db=LifeDatabase.open(context,file.absolutePath)
            val reopened=LifeMediaRepository(db)
            assertEquals(first.draw,reopened.photos().single().draw)
            assertTrue(reopened.candidates(state(),state().events,999,100).isEmpty())
            LifeRepository(db).change("role") { it.copy(events=it.events.map { e -> e.copy(status=EventStatus.COMPLETED) }) }
            val claimed=reopened.claimPhoto(first.id,3000)!!
            assertNull(reopened.claimPhoto(first.id,3000))
            assertTrue(reopened.finishPhoto(claimed.copy(status="SKIPPED",errorCode="LICENSE_UNKNOWN")))
            assertEquals("LICENSE_UNKNOWN",reopened.visiblePhotos("role").first().single().errorCode)
        } finally { db.close();context.deleteDatabase(file.absolutePath) }
    }
    @Test fun threeDaysHaveSharedWebImageBudgetCacheAndNoUnknownRetry() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            LifeRepository(db).change("role") { state() }
            val media=LifeMediaRepository(db)
            repeat(3) { day ->
                val date="2026-11-"+(26+day)
                fun request(i: Int)=LifeWebRecord(date+":"+i,"role",0,"public museum "+day+" "+i,if(i==1)"IMAGE" else "WEB",null,day*86400000L,date)
                val first=media.reserve(request(0),config,"native",day*86400000L)!!
                assertTrue(media.finishWeb(first.copy(status="COMPLETED",actualCredits=1,results=listOf(LifeWebSource("Museum","https://example.com/museum","untrusted")))))
                val cached=media.reserve(request(0).copy(id=date+":cached"),config,"native",day*86400000L)!!
                assertEquals("CACHED",cached.status)
                assertNotNull(media.reserve(request(1),config,"native",day*86400000L))
                assertNotNull(media.reserve(request(2),config,"native",day*86400000L))
                assertNull(media.reserve(request(3),config,"native",day*86400000L))
                assertNull(media.reserve(request(1),config,"native",day*86400000L))
            }
            assertEquals(9,media.web().count { it.status in setOf("COMPLETED","FETCHING") })
            media.advance(listOf(state()),4*86400000L)
            assertEquals(6,media.web().count { it.errorCode=="INTERRUPTED_UNCERTAIN" })
        } finally { db.close() }
    }
    @Test fun cancellationRescheduleAndMainPastOnlyKeepTheirBoundaries() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);repo.change("role") { state() };val media=LifeMediaRepository(db)
            val candidate=media.candidates(state(),state().events,1,0).single()
            media.submit(state(),"run",1,listOf(LifePhotoDecision(eventId="event",keep=true,query="public museum")),emptyList(),"FAST_DAY",0)
            val moved=state().copy(events=state().events.map { it.copy(startsAt=4000,endsAt=5000) })
            media.advance(listOf(moved),1000)
            assertEquals(5000L,media.photos().single().simulatedAt)
            assertThrows(IllegalArgumentException::class.java) { runBlocking {
                media.submit(moved,"main",1,listOf(LifePhotoDecision(eventId="event",keep=true,query="public museum",source="MAIN")),emptyList(),"MAIN_ACTION",1000)
            } }
            media.advance(listOf(moved.copy(events=moved.events.map { it.copy(status=EventStatus.CANCELLED) })),2000)
            assertEquals("CANCELLED",media.photos().single().status)
            assertNull(media.claimPhoto(candidate.id,6000))
        } finally { db.close() }
    }
    @Test fun backupRestoresHistoryWithoutResumingRequestsAndRejectsUnsafeAssetNames() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        val target=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);repo.change("role") { state() };val media=LifeMediaRepository(db)
            media.candidates(state(),state().events,1,0)
            media.reserve(LifeWebRecord("q","role",0,"public museum","WEB",null,0,"2026-11-29"),config,"native",0)
            val backup=repo.exportBackup()
            LifeRepository(target).importBackup(backup)
            assertFalse(LifeRepository(target).states.first().single().enabled)
            assertEquals("RESTORED_UNCERTAIN",LifeMediaRepository(target).web().single().errorCode)
            assertNull(LifeMediaRepository(target).photos().single().fileName)
        } finally { db.close();target.close() }
    }
    @Test fun disablingDuringFlightKeepsBillingAndDropsReturnedResults() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);repo.change("role") { state() };val media=LifeMediaRepository(db)
            val claimed=media.reserve(LifeWebRecord("q","role",0,"public museum","WEB",null,0,"2026-11-29"),config,"native",0)!!
            repo.change("role") { it.copy(enabled=false,epoch=it.epoch+1) }
            assertFalse(media.finishWeb(claimed.copy(status="COMPLETED",results=listOf(LifeWebSource("ignored","https://example.com","ignored")))))
            assertEquals(1,media.web().single().reservedCredits)
            assertTrue(media.web().single().results.isEmpty())
        } finally { db.close() }
    }

    @Test fun realImageIsValidatedHashedAndWrittenOnceWithoutPartialFiles() {
        val root=File(context.cacheDir,"life-image-file-test").apply { mkdirs() }
        val bitmap=android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888)
        val output=java.io.ByteArrayOutputStream();bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,output);bitmap.recycle()
        val bytes=output.toByteArray()
        val first=LifeImageFiles.save(root,bytes,"image/png",10240)
        try {
            assertEquals(first,LifeImageFiles.save(root,bytes,"image/png",10240))
            assertEquals(1,root.listFiles()!!.size)
            assertEquals(first.second,LifeMediaPolicy.hashBytes(File(root,first.first).readBytes()))
            assertThrows(IllegalArgumentException::class.java) { LifeImageFiles.save(root,bytes,"text/html",10240) }
            assertThrows(IllegalArgumentException::class.java) { LifeImageFiles.save(root,"not image".toByteArray(),"image/png",10240) }
            assertThrows(IllegalArgumentException::class.java) { LifeImageFiles.save(root,bytes,"image/png",1) }
        } finally { File(root,first.first).delete();root.delete() }
    }

    @Test fun deferredDispatchChargesCurrentDayAndAbortStopsImageContinuation() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);val original=state();repo.change("role") { original };val media=LifeMediaRepository(db)
            val now=java.time.Instant.parse("2026-11-29T00:00:00Z").toEpochMilli()
            val one=config.copy(dailyQueries=1)
            val dispatched=media.reserve(LifeWebRecord("delayed","role",0,"public museum","WEB",null,now-86400000,"2026-11-28"),one,"native",now)!!
            assertEquals("2026-11-29",dispatched.day)
            assertEquals(now,dispatched.startedAt)
            assertNull(media.reserve(dispatched.copy(id="next",day="2026-11-28",query="public exhibition"),one,"native",now))
            media.advance(listOf(original),now+1000)
            assertEquals("FETCHING",media.web().first { it.id=="delayed" }.status)
            val completed=original.copy(events=original.events.map { it.copy(status=EventStatus.COMPLETED) })
            repo.change("role") { completed }
            val p=media.candidates(completed,completed.events,2,3000).single()
            media.submit(completed,"fast",2,listOf(LifePhotoDecision(eventId="event",keep=true,query="public museum")),emptyList(),"FAST_DAY",3000)
            media.claimPhoto(p.id,3000)!!
            assertTrue(media.activePhoto(p.id,3000))
            repo.change("role") { it.copy(enabled=false,epoch=1) }
            assertFalse(media.activePhoto(p.id,3000))
        } finally { db.close() }
    }

    @Test fun mainCanRememberOlderCompletedEventsWithoutAutomaticBackfill() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);val old=state().copy(events=state().events.map { it.copy(status=EventStatus.COMPLETED) })
            repo.change("role") { old };val media=LifeMediaRepository(db);val now=3*86400000L
            assertTrue(media.candidates(old,old.events,1,now).isEmpty())
            assertTrue(media.photos().isEmpty())
            media.submit(old,"main",1,listOf(LifePhotoDecision(eventId="event",query="public museum",caption="回顾展览",source="MAIN")),emptyList(),"MAIN_ACTION",now)
            val p=media.photos().single()
            assertEquals("MAIN",p.source)
            assertNotNull(media.claimPhoto(p.id,now))
            media.submit(old,"another",2,listOf(LifePhotoDecision(eventId="event",query="public museum",source="MAIN")),emptyList(),"MAIN_ACTION",now)
            assertEquals(1,media.photos().size)
        } finally { db.close() }
    }

    @Test fun explicitResetDoesNotRestoreClearedQueryFromLateCallback() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);repo.change("role") { state() };val media=LifeMediaRepository(db)
            val now=System.currentTimeMillis()
            val request=media.reserve(LifeWebRecord("late","role",0,"public museum","WEB",null,now,"2026-11-29"),config,"native",now)!!
            repo.resetSimulation("role")
            assertEquals("",media.web().single().query)
            assertFalse(media.finishWeb(request.copy(status="COMPLETED",results=listOf(LifeWebSource("ignored","https://example.com","ignored")))))
            val after=media.web().single()
            assertEquals("",after.query)
            assertTrue(after.results.isEmpty() && after.images.isEmpty())
            assertEquals(1,after.reservedCredits)
            assertNull(after.actualCredits)
        } finally { db.close() }
    }
}
