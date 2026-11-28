package cn.linchuan.life

import java.time.Instant
import java.time.ZoneId

data class LifeRecoveryEligibility(val allowed: Boolean,val code: String,val detail: String,val day: String,
    val callsUsed: Int,val callsLimit: Int,val tokensUsed: Long,val tokensLimit: Int,val referenceReserve: Int)
object LifeRecoveryPolicy {
    fun assess(state: LifeState,parent: LifeRun?,runs: List<LifeRun>,now: Long): LifeRecoveryEligibility {
        val day=Instant.ofEpochMilli(now).atZone(ZoneId.of(state.configuration.zoneId)).toLocalDate().toString()
        val config=state.configuration
        val charged=runs.filter { it.roleId==state.roleId && it.day==day && it.mode.startsWith("FAST_") && it.status!="REJECTED" }
        val used=charged.sumOf { (it.actualTokens ?: it.reservedTokens).toLong() }
        fun result(code: String,reason: String)=LifeRecoveryEligibility(code=="READY",code,reason,day,charged.size,config.fastDailyCalls,used,config.fastDailyTokens,parent?.reservedTokens ?: 0)
        if(parent==null || parent.roleId!=state.roleId)return result("RUN_MISSING","原任务不存在或不属于此角色。")
        if(parent.mode!="FAST_DAY" || parent.purpose!="SIMULATION")return result("NOT_DAY_SIMULATION","此记录不是可恢复的每日模拟。")
        if(parent.day!=day)return result("DATE_MISMATCH","原任务日期为"+parent.day+"，当前角色日期为"+day+"；不能恢复昨日或其他日期的任务。")
        if(!state.enabled)return result("LIFE_DISABLED","此角色生活已暂停。")
        if(config.fastModelId.isBlank())return result("MODEL_UNCONFIGURED","尚未配置生活快速模型。")
        if(parent.epoch!=state.epoch || parent.configVersion!=state.configVersion)return result("CONFIG_CHANGED","原任务的配置版本或epoch已变化（更换模型也会变化），原计划不能在新配置下静默重放；保留原记录和费用，等待下一次正常日模拟。")
        if(parent.retryOf!=null || runs.any { it.retryOf==parent.id && it.status!="REJECTED" })return result("ALREADY_RETRIED","此任务已有一次恢复尝试，不再重复恢复。")
        if(parent.status!="FAILED" && !(parent.status=="RESERVED" && parent.createdAt==0L))return result("STATUS_NOT_RECOVERABLE","原任务未处于失败或旧版未确认状态，不能恢复。")
        if(parent.privateInput.isBlank())return result("ORIGINAL_PLAN_MISSING","旧记录没有可复用的原始随机计划，不能重新抽取并冒充恢复。")
        val validPlan=runCatching {
            val json=kotlinx.serialization.json.Json { ignoreUnknownKeys=true }
            val plan=if(parent.privateInput.trim().startsWith("["))NativeLifePlan(rolls=json.decodeFromString<List<Int>>(parent.privateInput)) else json.decodeFromString<NativeLifePlan>(parent.privateInput)
            plan.rolls.size==16 && plan.rolls.all { it in 1..100 } && plan.events.all { it.roleId==state.roleId }
        }.getOrDefault(false)
        if(!validPlan)return result("ORIGINAL_PLAN_INVALID","原随机计划缺失、格式不完整或角色不符；不能重抽代替恢复。")
        if(charged.any { it.mode=="FAST_DAY" && it.purpose=="SIMULATION" && it.status=="COMPLETED" })return result("DAY_ALREADY_COMPLETED","今天已有完成的每日模拟。")
        if(charged.size>=config.fastDailyCalls)return result("CALL_BUDGET_EXHAUSTED","今日快速调用次数不足：失败调用和独立测试均计入，恢复需要另一次额度。")
        if(used+parent.reservedTokens>config.fastDailyTokens)return result("TOKEN_BUDGET_EXHAUSTED","今日快速Token预算不足：未知用量继续保留原预留，恢复另占预算。")
        return result("READY","允许同日期、同配置恢复一次；复用原计划。旧预留仅作参考，最终请求预算仍会再次校验。")
    }
}
