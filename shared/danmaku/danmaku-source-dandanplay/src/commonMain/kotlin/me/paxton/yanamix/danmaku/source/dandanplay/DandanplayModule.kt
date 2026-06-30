package me.paxton.yanamix.danmaku.source.dandanplay

import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * 弹弹play provider 的 Koin 装配模块。
 *
 * 注册 [DandanplayProvider] 为 [DanmakuProvider]，供 [RealDanmakuUseCase] 通过
 * `getAll<DanmakuProvider>()` 收集。若本模块未装配，弹幕加载链路将因无可用 provider
 * 而直接返回 Failure（"No enabled danmaku providers"）。
 */
val dandanplayModule = module {
    single {
        DandanplayProvider(
            client = DandanplayClient(
                tokenStore = get<TokenStore>(),
                logger = getOrNull(),
            ),
        )
    } bind DanmakuProvider::class
}
