package me.paxton.yanamix.domain.settings

/**
 * 向数据源层提供「当前媒体图片质量档位」的抽象。
 *
 * 数据源模块（datasource:emby）不依赖 shared:data，看不到 `SettingsRepository`；故由 app 组装层用
 * `SettingsRepository.mediaImageQuality` 实现本接口后注入数据源，使 URL 生成能按用户档位派生服务端
 * 缩略图尺寸（见 ADR-0030 v1.10）。数据源依赖此抽象而非具体设置仓库，保持分层与可测。
 *
 * [current] 为同步读取：图片 URL 在列表/详情映射的瞬间生成（`MediaImage.url` 为不可变字符串），
 * 需要当下即取档位。实现应返回当前已缓存的档位值（如 `StateFlow.value`），不做挂起 IO。
 * 默认实现返回 [MediaImageQuality.Default]，供未注入的 preview/测试使用。
 */
fun interface ImageSizeTierProvider {
    fun current(): MediaImageQuality

    companion object {
        val Default: ImageSizeTierProvider = ImageSizeTierProvider { MediaImageQuality.Default }
    }
}
