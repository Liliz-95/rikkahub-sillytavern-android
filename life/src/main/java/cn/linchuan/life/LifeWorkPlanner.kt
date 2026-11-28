package cn.linchuan.life

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Random

@Serializable
data class NativeLifePlan(val rolls: List<Int> = emptyList(), val events: List<LifeEvent> = emptyList(), val bindings: List<LifeEventBinding> = emptyList(), val photoSeed: Long = 0)

/** Template/duration/outcome selection is native and persisted before the one normal model call. */
object LifeWorkPlanner {
    fun prepare(life: LifeState, world: LifeWorldSave, now: Long, seed: Long, week: Boolean = false): NativeLifePlan {
        val rng=Random(seed)
        val rolls=List(16) { rng.nextInt(100)+1 }
        val zone=ZoneId.of(life.configuration.zoneId)
        val today=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val config=world.meta.configuration
        val planned=mutableListOf<LifeEvent>()
        val bindings=mutableListOf<LifeEventBinding>()
        val active=world.projects.filter { it.status==LifeProjectStatus.ACTIVE }
        fun outcome(title: String): HiddenOutcome {
            val roll=rng.nextInt(100)+1
            val level=life.configuration.outcomeWeights.levelFor(roll)
            val detail=listOf("进展受阻","进展有限","正常推进","进展顺利","进展突出")[level.ordinal]
            return HiddenOutcome(roll,level,title+"："+detail+"（模拟）",life.configVersion)
        }
        fun failedGate(project: LifeProject): Boolean {
            val stage = project.stages[project.currentStage]
            val since = stage.track.settlements.minOfOrNull { it.settledAt } ?: Long.MAX_VALUE
            return project.gates.any { it.stageId == stage.id && !it.passed && it.at >= since }
        }
        fun addBinding(event: LifeEvent) {
            val project=active.find { it.id==event.projectId } ?: return
            val stage=project.stages[project.currentStage]
            if(stage.id!=event.projectStageId || stage.track.id!=event.projectTrackId) return
            val gate=stage.requiresGate && stage.track.status==LifeTrackStatus.FINISHED
            if(!gate && stage.track.status!=LifeTrackStatus.ACTIVE) return
            if(gate && failedGate(project)) return
            bindings += LifeEventBinding(event.id,projectId=project.id,projectStageId=stage.id,expectedProjectTrackId=stage.track.id,
                workTemplateId=event.workTemplateId,ruleSnapshot=config.workRule,gateCheck=gate)
        }
        if(!week) life.events.filter { event -> event.status==EventStatus.PLANNED && event.startsAt>=now+60000 && Instant.ofEpochMilli(event.startsAt).atZone(zone).toLocalDate()==today && event.outcome==null &&
            !event.sharedBackground && event.category=="ACTIVITY" && event.title in setOf("工作安排","会议","运动","兴趣活动","社交安排") &&
            world.bindings.none { binding -> binding.eventId==event.id && binding.trackId?.let { id -> world.tracks.any { it.id==id && it.unit==LifeProgressUnit.COMPLETION } }==true }
        }.forEach { old ->
            val event=old.copy(outcome=outcome(old.title)); planned+=event; addBinding(event)
        }
        if(!world.meta.linchuanPreset && active.isEmpty()) return NativeLifePlan(rolls,planned,bindings)
        val dates=if(week) (1L..7L).map { today.plusDays(it) } else listOf(today)
        dates.forEach { date ->
            if(date.dayOfWeek.value !in config.workDays) return@forEach
            fun at(time: String)=date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
            fun fits(start: Long,end: Long)=start>=now+60000 && end>start && (life.events+planned).none { it.status !in setOf(EventStatus.CANCELLED,EventStatus.SKIPPED,EventStatus.FAILED) && start<it.endsAt && end>it.startsAt }
            fun recurring(key: String,title: String,time: String,minutes: Int) {
                val start=at(time); val end=start+minutes*60000L
                if(!fits(start,end)) return
                val event=LifeEvent(life.roleId+":work:"+date+":"+key,life.roleId,title,start,end,
                    outcome=if(week)null else outcome(title),privateDescription=title+"（既定职责，模拟）",descriptionSafeForMain=true,workTemplateId=key)
                planned+=event
            }
            recurring("RISK","工作安排",config.workStart,10)
            if(date.dayOfWeek.value==1) recurring("TEAM","会议","10:00",30)
            var first=date.withDayOfMonth(1)
            while(first.dayOfWeek.value !in config.workDays && config.workDays.isNotEmpty()) first=first.plusDays(1)
            if(date==first) recurring("MONTHLY_REVIEW","工作安排","16:30",45)
            if(week) return@forEach
            val segments=listOf(at(config.workStart) to minOf(at("12:00"),at(config.workEnd)),maxOf(at("13:30"),at(config.workStart)) to at(config.workEnd))
            var used=0
            var cursor=maxOf(at(config.workStart),now+60000)
            repeat(8) { slot ->
                val gap=segments.flatMap { (left,right) ->
                    var position=maxOf(left,cursor)
                    val gaps=mutableListOf<Pair<Long,Long>>()
                    (life.events+planned).filter { it.endsAt>position && it.startsAt<right && it.status !in setOf(EventStatus.CANCELLED,EventStatus.SKIPPED,EventStatus.FAILED) }.sortedBy { it.startsAt }.forEach { event ->
                        if(event.startsAt>position) gaps+=position to minOf(event.startsAt,right)
                        position=maxOf(position,event.endsAt)
                    }
                    if(position<right) gaps+=position to right
                    gaps
                }.firstOrNull { (it.second-it.first)>=30*60000L } ?: return@repeat
                val free=((gap.second-gap.first)/60000).toInt()
                val remaining=config.maxWeightedMinutesPerDay-used
                val minutesAvailable=minOf(free,remaining)
                if(minutesAvailable<30) return@repeat
                val projects=active.filter { p -> val stage=p.stages[p.currentStage]; stage.track.status==LifeTrackStatus.ACTIVE }
                val pool=config.workTemplates.filter { t -> !t.recurring && t.weight>0 && t.minMinutes<=minutesAvailable &&
                    (t.eligibleStages.isEmpty() || projects.any { it.stages[it.currentStage].id in t.eligibleStages }) }
                val total=pool.sumOf { it.weight.toLong() }
                if(total<=0) return@repeat
                val template=LifeWorkTemplates.select(pool,Math.floorMod(rng.nextLong(),total)) ?: return@repeat
                val max=minOf(template.maxMinutes,minutesAvailable)
                val duration=template.minMinutes+rng.nextInt(max-template.minMinutes+1)
                val commitments=(life.events+planned).filter { it.category!="FREE_WINDOW" && it.startsAt<at(config.workEnd) && it.endsAt>at(config.workStart) }.sumOf { (minOf(it.endsAt,at(config.workEnd))-maxOf(it.startsAt,at(config.workStart))).coerceAtLeast(0)/60000 }
                val windowMinutes=(at(config.workEnd)-at(config.workStart))/60000-90
                if(windowMinutes-commitments-duration<config.minimumFreeWorkMinutes) return@repeat
                val matches=projects.filter { it.stages[it.currentStage].id in template.eligibleStages || template.id == "W03" && it.stages[it.currentStage].id == "RUN" }
                val project=if(matches.isEmpty()) null else matches[rng.nextInt(matches.size)]
                val stage=project?.stages?.get(project.currentStage)
                val start=gap.first; val end=start+duration*60000L
                val event=LifeEvent(life.roleId+":work:"+date+":"+slot,life.roleId,"工作安排",start,end,outcome=outcome(template.name),
                    placeId=config.workPlaceId?.takeIf { id -> life.configuration.places.any { it.id==id } },privateDescription=template.name,descriptionSafeForMain=true,
                    projectId=project?.id,workTemplateId=template.id,projectStageId=stage?.id,projectTrackId=stage?.track?.id)
                planned+=event; addBinding(event); used+=duration; cursor=end
            }
            active.filter { p -> val stage=p.stages[p.currentStage]; stage.requiresGate && stage.track.status==LifeTrackStatus.FINISHED && !failedGate(p) }.take(1).forEach { project ->
                val stage=project.stages[project.currentStage]
                val start=at("15:30"); val end=start+30*60000
                if(fits(start,end)) {
                    val event=LifeEvent(life.roleId+":gate:"+date+":"+stage.track.id,life.roleId,"工作安排",start,end,outcome=outcome("阶段独立验证"),
                        privateDescription=stage.name+"独立验证",descriptionSafeForMain=true,projectId=project.id,workTemplateId="GATE",projectStageId=stage.id,projectTrackId=stage.track.id)
                    planned+=event; addBinding(event)
                }
            }
        }
        return NativeLifePlan(rolls,planned,bindings)
    }
}
