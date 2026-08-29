package me.paxton.yanamix.data.experiment

/**
 * # 临时性能实验开关（ADR-0051 的 A/B 归因），**用完必须删除**
 *
 * ADR-0051 把 `CachingMediaRepository` 的全部读写搬到 `Dispatchers.IO`，理由是此前
 * `shared/data` 全树零 `withContext`，而所有页面 Holder 的作用域都派生自 Compose 主线程调度器
 * ⇒ SQLDelight 阻塞查询 + DTO→domain 映射跑在 UI 线程、落在页面推入动画那几帧内。
 *
 * 但**收益尚未实测**。而按台账 §四「首轮验收局限 2」，同机同路径的**跑间方差可达 1.7×**，
 * 又因 run8 基线的图片档位未被记录（同一类疏漏的第三次），拿新一轮去比 run8 的数字并不可靠。
 * 故提供本开关，使同一台机器、同一批设置、同一次坐下的两轮之间只差这一个变量：
 *
 * ```
 * -Pyanamix.experiment.storageMainThread=1   # 复原旧行为：留在调用方（主线程）调度器
 * ```
 *
 * 缺省不生效，行为与本文件不存在时完全一致（即生产的 `Dispatchers.IO`）。
 *
 * 注意：这**不是**运行期可切换项——`storageContext` 是构造参数、经 Koin `single` 注入，
 * 故两档必须分两次启动进程。这也是为什么必须让样本自带标注（探针会记 `存储调度器=` 一栏）。
 *
 * **PowerShell 必须给 `-P` 参数加引号**，否则会被在第一个 `.` 处拆成两个参数。
 */
object StorageDispatcherExperiment {

    private const val MainThreadProperty = "yanamix.experiment.storageMainThread"

    /** 为真表示复原「仓储读写留在调用方调度器」的旧行为。 */
    val forceCallerThread: Boolean = runCatching {
        System.getProperty(MainThreadProperty)?.trim()?.lowercase() in setOf("1", "true", "yes")
    }.getOrDefault(false)

    /** 打进实验日志的配置摘要，使每条样本自带单变量标注。 */
    fun describe(): String = if (forceCallerThread) "调用方线程(旧)" else "IO(生产)"
}
