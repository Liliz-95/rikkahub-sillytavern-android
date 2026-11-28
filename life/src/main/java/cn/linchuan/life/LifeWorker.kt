package cn.linchuan.life

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

class LifeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val now = System.currentTimeMillis()
        val repository = LifeRepository(LifeDatabase.get(applicationContext))
        repository.expireRuns(now)
        val states = repository.advanceAll(now)
        externalProcessor?.invoke(applicationContext, states, now)
        states.forEach { schedule(applicationContext, it, now) }
        return Result.success()
    }

    companion object {
        @Volatile var externalProcessor: (suspend (Context,List<LifeState>,Long)->Unit)? = null
        /** WorkManager persists across process death and reboot; no exact alarm, polling or foreground service. */
        fun recover(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("life-recovery", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LifeWorker>().build())
        }
        fun schedule(context: Context, state: LifeState, now: Long = System.currentTimeMillis()) {
            if (!state.enabled) return
            val next = state.events.filter { it.status == EventStatus.PLANNED || it.status == EventStatus.RUNNING }
                .flatMap { listOf(it.startsAt, it.endsAt) }.plus(listOfNotNull(state.nextWorldBoundary))
                .filter { it > now }.minOrNull() ?: return
            val request = OneTimeWorkRequestBuilder<LifeWorker>()
                .setInitialDelay((next - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .addTag("life:${state.roleId}").build()
            WorkManager.getInstance(context).enqueueUniqueWork("life:${state.roleId}:${state.epoch}:$next", ExistingWorkPolicy.KEEP, request)
        }
    }
}
