package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

// 项目 Shape 系统（ADR-0031 §1 / P-T7）：把 Material3 Shapes 的各级圆角统一映射到 Dimens 的
// corner radius tokens（cornerRadiusS/M/L/XL），让所有用 MaterialTheme.shapes.* 的组件
// （YanamixCard / YanamixActionSurface / YanamixHighlightableCard / ServerLogo / NavigationScaffold 等）
// 与直接用 RoundedCornerShape(cornerRadius*) 的组件（AsyncMediaImage / MediaPoster）圆角一致，
// 主题圆角改动只需改 Dimens 一处 token，全 app 跟随。
//
// extraSmall/S = 小控件（Switch、Chip、小按钮）；M = 卡片、输入框；L = 大卡片、对话框；XL = 大容器。
// full 保持 CircleShape（与 Dimens.cornerRadiusFull = Dp.Unspecified 的 CircleShape 语义对齐）。
val YanamixShapes: Shapes = Shapes(
    extraSmall = RoundedCornerShape(cornerRadiusS),
    small = RoundedCornerShape(cornerRadiusS),
    medium = RoundedCornerShape(cornerRadiusM),
    large = RoundedCornerShape(cornerRadiusL),
    extraLarge = RoundedCornerShape(cornerRadiusXL),
)
