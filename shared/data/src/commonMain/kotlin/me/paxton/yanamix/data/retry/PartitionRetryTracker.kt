package me.paxton.yanamix.data.retry

import kotlinx.coroutines.Job

/**
 * 分区重试的 Job 与 token 归属记账。key 由调用方提供，保留服务器、页签等各自的请求身份。
 *
 * 调用方仍决定请求资格、generation 与结果提交；LAZY Job 必须先 [attach] 再启动。
 * 与持有它的 Holder 一样，这个对象由同一请求调度上下文串行访问。
 */
class PartitionRetryTracker<K> {
    private val jobs = mutableMapOf<K, Job>()
    private var sequence = 0L
    private val tokens = mutableMapOf<K, Long>()

    fun begin(key: K): Long {
        jobs.remove(key)?.cancel()
        val token = ++sequence
        tokens[key] = token
        return token
    }

    fun attach(key: K, job: Job) {
        jobs[key] = job
    }

    fun contains(key: K): Boolean = tokens.containsKey(key)

    fun isCurrent(key: K, token: Long): Boolean = tokens[key] == token

    fun finish(key: K, token: Long) {
        if (tokens[key] != token) return
        tokens.remove(key)
        jobs.remove(key)
    }

    fun cancelAll() {
        jobs.values.forEach(Job::cancel)
        jobs.clear()
        tokens.clear()
    }
}
