# Stage 6 Fix Report: track language display and default selection

## Background

用户要求轨道副标题能显示双语语言代码，中文使用 BCP 47 `language-Script` 格式；设置页语言偏好只显示常见语言，中文只显示简体中文和繁体中文；偏好未命中时使用默认标记轨道；播放前 UI 需要显示自动选中的轨道。

## Change

- 将轨道语言摘要提取为音轨 / 字幕共用逻辑，识别到两种语言或文字时显示两个语言代码。
- 中文语言代码统一输出为 `zh-Hans` 或 `zh-Hant`。
- 设置语言偏好列表保留常见语言，并把中文拆为 `zh-Hans` / `zh-Hant`。
- 透传 datasource 默认轨标记，resolver 在偏好未命中时选择第一个默认轨道。
- UI 使用 resolver 写入的 `selectedTracks` 作为播放前选中状态。

## Required Fallback

触发条件：用户设置的音轨或字幕语言偏好没有匹配到当前播放源的可选轨道。

目的：按用户要求直接使用媒体源标记的默认轨道，避免偏好未命中时关闭字幕或没有明确选中音轨。

影响范围：仅影响播放准备阶段的自动 `SelectedTrackState`；用户手动切换轨道的路径不变；如果 datasource 没有提供默认标记，则不伪造选择。

## Test Plan

- `:shared:ui:mediaselect:allTests`
- `:shared:playback:playback-resolver:allTests`
- `:datasource:emby:allTests`
- `:shared:data:allTests`

## Risk

- 部分媒体只提供泛中文语言码且标题不含简繁信息时，摘要会按简体中文显示；后续若 datasource 能提供更精确 title / language tag，可直接得到更精确输出。
