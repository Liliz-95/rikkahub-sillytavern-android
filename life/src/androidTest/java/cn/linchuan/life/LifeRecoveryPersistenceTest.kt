package cn.linchuan.life

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LifeRecoveryPersistenceTest {
    @Test fun modelChangeRejectsOldRecoveryVisiblyWithoutRefundingOrCountingRejectedClick() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);val now=System.currentTimeMillis()
            repo.change("r") { it.copy(enabled=true,configuration=it.configuration.copy(fastModelId="fast",zoneId="UTC")) }
            val day=java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
            val run=LifeRun("old","r",day,"FAST_DAY",0,0,5465,privateInput=List(16) { 50 }.joinToString(",","[","]"))
            assertTrue(repo.reserve(run,3,24000));repo.failRun(run.id,"HTTP_PROVIDER_FAILURE","fixture",400)
            repo.change("r") { LifeTaskClock.configure(it,it.configuration.copy(fastModelId="replacement")) }
            val check=repo.recoveryStatus("r",run.id,now)
            assertEquals("CONFIG_CHANGED",check.code)
            repo.recoveryRejected("r",run.id,check,now)
            assertEquals(5465,db.dao().run(run.id)!!.reservedTokens);assertNull(db.dao().run(run.id)!!.actualTokens)
            assertEquals(1,repo.recoveryStatus("r",run.id,now).callsUsed)
            assertTrue(db.dao().allRuns().any { it.status=="REJECTED" && it.errorCode=="RECOVERY_CONFIG_CHANGED" })
        } finally { db.close() }
    }
    @Test fun actualUsageAboveReservationBlocksNextCallWithoutRewritingOriginalCharge() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,LifeDatabase::class.java).build()
        try {
            val repo=LifeRepository(db);repo.change("r") { it.copy(enabled=true) }
            val run=LifeRun("used","r","day","FAST_DAY",0,0,760,purpose="DIAGNOSTIC")
            assertTrue(repo.reserve(run,3,1000));repo.startRun(run.id,"model","model","provider",120,128)
            repo.receiveRun(run.id,"request",36,269,reportedTotal=1069)
            repo.complete(run.id,1069,emptyList())
            assertEquals(1069,db.dao().run(run.id)!!.actualTokens)
            assertEquals(760,db.dao().run(run.id)!!.reservedTokens)
            assertFalse(repo.reserve(run.copy(id="next"),3,1000))
        } finally { db.close() }
    }
}
