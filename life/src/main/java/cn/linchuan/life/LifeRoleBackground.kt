package cn.linchuan.life

import kotlinx.serialization.Serializable

/** Background and starting interests are not active projects, completed events or immutable preferences. */
@Serializable
data class LifeRoleBackground(val occupation: String,val interests: List<String>) {
    companion object {
        val LINCHUAN=LifeRoleBackground("基金合伙人；量化研究、风险管理与工作项目",
            listOf("力量训练（每周约4次为初始倾向，不强制补次数）、偶尔网球",
                "Steam/PC策略、经营与自动化：异星工厂、群星、文明、戴森球计划等",
                "爵士、新古典、独立摇滚：Bill Evans、坂本龙一、Radiohead、Nils Frahm等",
                "经济、数学、科技史、文学、建筑设计阅读；博尔赫斯、卡尔维诺等",
                "咖啡、建筑与工业设计、展览；电影、电视剧与综艺"))
    }
}
