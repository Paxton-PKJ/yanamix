package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// -- Spacing scale --
val spacingXS = 4.dp
val spacingS = 8.dp
val spacingM = 12.dp
val spacingL = 16.dp
val spacingXL = 24.dp
val spacingXXL = 32.dp

// 高亮卡片底色层与图片的间隙：spacingS + 1/4，用户明确要求的视觉间距。
val cardHighlightPadding = 10.dp

// -- Corner radius --
val cornerRadiusS = 4.dp
val cornerRadiusM = 8.dp
val cornerRadiusL = 12.dp
val cornerRadiusXL = 16.dp
val cornerRadiusFull = Dp.Unspecified // Shape: CircleShape

// -- Poster dimensions --
val posterWidth = 140.dp
val posterHeight = 210.dp
val posterWidthSmall = 100.dp
val posterHeightSmall = 150.dp
val backdropHeight = 180.dp

// -- Continue-watching (横向 16:9) 卡片尺寸 --
// 沿用媒体库继续观看卡的既有取值（宽 200dp / 图高 112dp ≈ 16:9），令牌化以便聚合历史等面复用。
val continueWatchingCardWidth = 200.dp
val continueWatchingCardImageHeight = 112.dp

// -- Icon sizes --
val iconSizeSmall = 16.dp
val iconSizeMedium = 24.dp
val iconSizeLarge = 32.dp

// -- Component sizes --
val buttonMinHeight = 48.dp
val cardElevation = 2.dp
