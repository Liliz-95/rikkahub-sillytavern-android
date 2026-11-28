package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
data class LifeShipment(val id: String,val quantities: Map<Int,Int>,val dispatchAt: Long,val arrivalAt: Long,val status: String="PLANNED") {
    init { require(id.matches(Regex("[A-Za-z0-9_-]{1,50}")) && quantities.isNotEmpty() && quantities.values.all { it>0 } && arrivalAt>dispatchAt && status in setOf("PLANNED","SHIPPED","DELIVERED")) }
}

object LifeLogistics {
    fun plan(state: LifeEconomy,plan: LifeDeliveryPlan,now: Long): LifeEconomy {
        val order=state.orders.first { it.id==plan.orderId }
        require(order.online && order.status in setOf(LifeOrderStatus.PAID,LifeOrderStatus.SHIPPED))
        require(plan.arrivalAt>maxOf(now,plan.dispatchAt) && plan.arrivalAt<=now+32L*86400000)
        if(plan.shipmentId==null) {
            require(order.shipments.isEmpty())
            if(plan.delay && order.dispatchAt!=null) {
                require(plan.dispatchAt==order.dispatchAt && plan.arrivalAt>=(order.arrivalAt ?: now))
                return state.copy(orders=state.orders.map { if(it.id==order.id) it.copy(arrivalAt=plan.arrivalAt,logisticsNote="模拟物流延误") else it })
            }
            require(plan.dispatchAt>=now)
            return LifeEconomyEngine.planDelivery(state,order.id,plan.dispatchAt,plan.arrivalAt)
        }
        require(order.shipments.isNotEmpty() || order.status==LifeOrderStatus.PAID)
        val previous=order.shipments.find { it.id==plan.shipmentId }
        if(previous!=null) {
            require(previous.status!="DELIVERED" && previous.quantities==plan.lineQuantities)
            require(if(previous.status=="SHIPPED") plan.dispatchAt==previous.dispatchAt else plan.dispatchAt>=now)
            require(plan.delay && plan.arrivalAt>=previous.arrivalAt)
        } else require(plan.dispatchAt>=now)
        val shipment=LifeShipment(plan.shipmentId,plan.lineQuantities,plan.dispatchAt,plan.arrivalAt,previous?.status ?: "PLANNED")
        val shipments=order.shipments.filterNot { it.id==shipment.id }+shipment
        require(shipments.size<=30 && shipments.map { it.id }.distinct().size==shipments.size)
        require(shipments.flatMap { it.quantities.keys }.all { it in order.lines.indices })
        order.lines.forEachIndexed { index,line -> require(shipments.sumOf { it.quantities[index] ?: 0 }<=line.quantity) }
        return state.copy(orders=state.orders.map { if(it.id==order.id) it.copy(shipments=shipments,dispatchAt=null,arrivalAt=null,logisticsNote=if(plan.delay)"模拟物流延误" else "模拟拆单配送") else it })
    }

    fun advance(state: LifeEconomy,now: Long): LifeEconomy {
        var next=state
        state.orders.forEach { original ->
            var order=next.orders.first { it.id==original.id }
            if(order.status==LifeOrderStatus.RETURN_REQUESTED && order.returnAt?.let { now>=it }==true) {
                val lots=next.stock.filter { it.sourceOrderId==order.id }
                val expected=if(order.shipments.isEmpty()) order.lines.groupBy { it.sku }.mapValues { it.value.sumOf { line -> line.quantity } }
                    else order.lines.mapIndexed { index,line -> line.sku to order.shipments.filter { it.status=="DELIVERED" }.sumOf { it.quantities[index] ?: 0 } }.groupBy({it.first},{it.second}).mapValues { it.value.sum() }
                val unused=lots.groupBy { it.sku }.all { (sku,stock) -> stock.sumOf { it.quantity }==(expected[sku] ?: 0) }
                if(!unused) {
                    next=next.copy(orders=next.orders.map { if(it.id==order.id) it.copy(returnAt=null,logisticsNote="物品已使用，全额退货待处理；未退款") else it })
                    return@forEach
                }
                next=next.copy(orders=next.orders.map { if(it.id==order.id) it.copy(status=LifeOrderStatus.RETURNED,returnAt=null,logisticsNote="模拟退货已接收") else it },
                    stock=next.stock.map { if(it.sourceOrderId==order.id) it.copy(quantity=0) else it })
                next=LifeEconomyEngine.refund(next,order.id,original.returnAt!!)
                return@forEach
            }
            if(order.shipments.isEmpty() || order.status !in setOf(LifeOrderStatus.PAID,LifeOrderStatus.SHIPPED)) return@forEach
            val shipments=order.shipments.map { shipment ->
                if(shipment.status=="DELIVERED") shipment else if(now>=shipment.arrivalAt) {
                    val stock=shipment.quantities.map { (index,quantity) ->
                        val line=order.lines[index]
                        LifeStock(order.id+":shipment:"+shipment.id+":"+index,line.sku,line.name,quantity,line.unit,line.food,order.id,shipment.arrivalAt)
                    }
                    require(next.stock.none { old -> stock.any { it.id==old.id } })
                    next=next.copy(stock=next.stock+stock)
                    shipment.copy(status="DELIVERED")
                } else if(now>=shipment.dispatchAt) shipment.copy(status="SHIPPED") else shipment
            }
            val allAllocated=order.lines.indices.all { index -> shipments.sumOf { it.quantities[index] ?: 0 }==order.lines[index].quantity }
            val status=if(allAllocated && shipments.all { it.status=="DELIVERED" }) LifeOrderStatus.DELIVERED else if(shipments.any { it.status!="PLANNED" }) LifeOrderStatus.SHIPPED else LifeOrderStatus.PAID
            order=order.copy(shipments=shipments,status=status)
            next=next.copy(orders=next.orders.map { if(it.id==order.id) order else it })
        }
        return next
    }
}
