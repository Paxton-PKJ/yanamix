package me.paxton.yanamix.videoplayer.backend.mediamp

import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/** Use the same usable, non-secure/non-tunneled codec query as ExoPlayer's default selector. */
@OptIn(UnstableApi::class)
internal fun probeAndroidMediampDecoders(): List<AndroidMediampDecoder> =
    AndroidMediampCodec.entries.flatMap { codec ->
        MediaCodecUtil.getDecoderInfos(codec.mimeType, /* secure= */ false, /* tunneling= */ false).map { decoder ->
            AndroidMediampDecoder(
                codec = codec,
                hardwareAccelerated = decoder.hardwareAccelerated,
                supportsHevcMain10 = codec == AndroidMediampCodec.Hevc && decoder.profileLevels.any {
                    it.profile == CodecProfileLevel.HEVCProfileMain10 ||
                        it.profile == CodecProfileLevel.HEVCProfileMain10HDR10 ||
                        it.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus
                },
                supportsMpeg4AdvancedSimple = codec == AndroidMediampCodec.Mpeg4Asp && decoder.profileLevels.any {
                    it.profile == CodecProfileLevel.MPEG4ProfileAdvancedSimple
                },
            )
        }
    }
