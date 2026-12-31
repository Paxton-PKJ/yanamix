package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import me.paxton.yanamix.danmaku.api.DanmakuProvider
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose

/**
 * dandanplay-compatible provider 的 Koin 装配模块（ADR-0032）。
 *
 * 注册 [DandanplayCompatibleProvider] 为 [DanmakuProvider]，供 [RealDanmakuUseCase] 通过
 * `getAll<DanmakuProvider>()` 收集。该 provider 不依赖 TokenStore（无需签名凭证）。
 */
val dandanplayCompatibleModule get() = module {
    single {
        DandanplayCompatibleClient(logger = getOrNull())
    } onClose { it?.close() }
    single {
        DandanplayCompatibleProvider(
            client = get(),
        )
    } bind DanmakuProvider::class
}
