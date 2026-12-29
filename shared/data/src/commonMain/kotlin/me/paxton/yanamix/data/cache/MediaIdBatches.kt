package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/*
 * 「id 列表 → IN ?」语句的分批入口。批大小与依据见 [MediaSummaryBatchSize]：Android 旧系统库的
 * 宿主参数上限默认 999，一条语句不能带无界的 id 列表（docs/development/data/local-membership.md）。
 *
 * 分批只是实现细节：先去重再分批，每个 id 恰好落在一批里，因此按 id 分组/索引的结果与单条语句相同；
 * 不截断、不设条数上限。不超过一批时仍是原来那一条语句。
 */

/** 分批查询并按批次顺序拼接结果。 */
internal inline fun <T> Collection<String>.selectInBatches(query: (List<String>) -> List<T>): List<T> {
    val ids = distinct()
    return if (ids.size <= MediaSummaryBatchSize) query(ids) else ids.chunked(MediaSummaryBatchSize).flatMap(query)
}

/** 分批执行写语句（UPDATE / DELETE）。空列表不发语句。 */
internal inline fun Collection<String>.executeInBatches(statement: (List<String>) -> Unit) {
    distinct().chunked(MediaSummaryBatchSize).forEach(statement)
}

/**
 * 分批订阅：每批一个查询监听，任一批变化时重发拼接后的全部结果。
 * 不超过一批时就是原来那一个监听，订阅数与查询次数不变。
 */
internal fun <T : Any> Collection<String>.observeInBatches(
    context: CoroutineContext,
    query: (List<String>) -> Query<T>,
): Flow<List<T>> {
    val ids = distinct()
    if (ids.size <= MediaSummaryBatchSize) return query(ids).asFlow().mapToList(context)
    val batches = ids.chunked(MediaSummaryBatchSize).map { batch -> query(batch).asFlow().mapToList(context) }
    return combine(batches) { rows -> rows.flatMap { it } }
}
