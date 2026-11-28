package cn.linchuan.life

object LifeFollowUpTransactions {
    data class Result(val life: LifeState,val world: LifeWorldSave)
    fun apply(life: LifeState,world: LifeWorldSave,runId: String,events: List<LifeEvent>,
        proposals: List<LifeFollowUpProposal>,decisions: List<LifeFollowUpDecision>,responses: List<LifeFollowUpResponse>,now: Long): Result {
        require(proposals.size<=5 && decisions.size<=3 && responses.size<=5)
        require(decisions.map { it.offerId }.distinct().size==decisions.size && responses.map { it.offerId }.distinct().size==responses.size)
        var state=life; var next=world
        proposals.forEachIndexed { index, p ->
            val event=state.events.find { it.id==p.sourceEventId } ?: return@forEachIndexed
            if(event.category!="ACTIVITY" || (!event.important && event.outcome==null)) return@forEachIndexed
            var contactId=p.contactId?.takeIf { id -> next.contacts.any { it.id==id } }
            p.contactName?.takeIf { it.length in 1..100 }?.let { name ->
                fun normalized(value: String)=java.text.Normalizer.normalize(value.trim(),java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
                val known=next.contacts.find { normalized(it.name)==normalized(name) }
                contactId=known?.id ?: "encounter:"+java.security.MessageDigest.getInstance("SHA-256").digest(normalized(name).toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
                if(known==null) next=next.copy(contacts=next.contacts+LifeContact(contactId!!,name,p.contactOccupation.take(200),"模拟事件中的外部联系"))
            }
            require(p.expiresAt<=now+366L*86400000)
            val offer=LifeFollowUp(runId+":follow:"+index,state.roleId,event.id,LifeFollowUpEngine.fingerprint(event),p.kind,p.summary,contactId,p.topic,now,p.expiresAt,
                p.proposedStart,p.proposedEnd,p.requiresUserAgreement,feeCents=p.feeCents)
            next=next.copy(offers=LifeFollowUpEngine.create(state,next.offers,offer,now,next.meta.configuration.followUpLimits))
        }
        responses.forEach { response -> next=next.copy(offers=LifeFollowUpEngine.respond(state,next.offers,response,now)) }
        decisions.forEach { decision ->
            val advanced=LifeFollowUpEngine.advance(state,next.offers,now)
            next=next.copy(offers=advanced)
            val offer=advanced.first { it.id==decision.offerId && it.roleId==state.roleId }
            require(offer.status==FollowUpStatus.OPEN && offer.version==decision.expectedVersion)
            when(decision.action) {
                "DECLINE" -> next=next.copy(offers=LifeFollowUpEngine.decline(state,advanced,offer.id,decision.expectedVersion,now))
                "DEFER" -> next=next.copy(offers=LifeFollowUpEngine.defer(state,advanced,decision,now))
                "COUNTEROFFER" -> next=next.copy(offers=LifeFollowUpEngine.counter(state,advanced,decision,now))
                "ACCEPT","ASK_USER" -> {
                    if(offer.requiresUserAgreement && offer.userAgreedAt==null || decision.action=="ASK_USER") {
                        val id="follow-up:"+offer.id
                        if(state.joint.items.none { it.id==id }) {
                            val item=JointItem(id,JointKind.DECISION,offer.summary,"收到一个可选模拟邀约","想听听你的意见",now,offer.expiresAt,
                                "未确认则不安排双方承诺",keywords=listOf(offer.topic))
                            state=state.copy(joint=JointEngine.put(state.joint,item))
                        }
                    } else {
                        val event=events.first { it.id==offer.id+":accepted" }
                        val result=LifeFollowUpEngine.accept(state,advanced,offer.id,decision.expectedVersion,event,offer.userAgreedAt!=null,now)
                        state=result.life; next=next.copy(offers=result.offers)
                    }
                }
                "IGNORE" -> Unit
                else -> error("LIFE_FOLLOWUP_ACTION_UNSUPPORTED")
            }
        }
        return Result(state,next)
    }
}
