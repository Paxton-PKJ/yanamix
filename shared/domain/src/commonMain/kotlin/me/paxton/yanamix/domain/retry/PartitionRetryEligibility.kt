package me.paxton.yanamix.domain.retry

import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.error.DomainError

/** 聚合内容只对瞬时外部失败自动退避；确定性领域错误直接交给对应服务器 UI。 */
fun <T> ServerPartition<T>.hasRetryableContentFailure(): Boolean =
    when (val error = (status as? PartitionStatus.Degraded)?.error) {
        is DomainError.NetworkFailure -> true
        is DomainError.ResponseFailure -> error.statusCode?.isTransientHttpStatus() == true
        else -> false
    }
