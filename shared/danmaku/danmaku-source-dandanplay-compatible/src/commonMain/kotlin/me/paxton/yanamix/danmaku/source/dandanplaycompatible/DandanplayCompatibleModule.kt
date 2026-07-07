package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.platform.api.logging.AppLogger
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * dandanplay-compatible provider 的 Koin 装配模块（ADR-0032）。
 *
 * 注册 [DandanplayCompatibleProvider] 为 [DanmakuProvider]，供 [RealDanmakuUseCase] 通过
 * `getAll<DanmakuProvider>()` 收集。该 provider 不依赖 TokenStore（无需签名凭证）。
 */
val dandanplayCompatibleModule = module {
    single {
        DandanplayCompatibleProvider(
            client = DandanplayCompatibleClient(
                logger = getOrNull(),
            ),
        )
    } bind DanmakuProvider::class
}
