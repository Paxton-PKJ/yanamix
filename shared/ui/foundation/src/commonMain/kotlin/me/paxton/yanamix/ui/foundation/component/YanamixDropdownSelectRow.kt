package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 单选设置行的**折叠形态**：整行可点，右侧显示当前值 + 下拉箭头；点击就地展开
 * [YanamixDropdownMenu] 列出全部档位，当前项带勾。
 *
 * 相对 [YanamixSelectionRow]（每个档位占一行的 RadioButton 列表）的适用场景：档位多且互斥
 * （如 5 档内存容量 × 2 个方向 + 6 档磁盘上限＝16 行），平铺会把一个分组撑成长列表，
 * 折叠后每项只占一行且当前值一眼可见。少量档位（2~3 个，且各项需要 summary 说明）仍用
 * [YanamixSelectionRow]。
 *
 * **菜单锚定在右侧当前值这一小块上，而不是整行**：M3 的 `DropdownMenuPositionProvider` 优先让
 * 菜单左边缘对齐锚点左边缘，锚定整行（全宽）会让菜单固定从行的最左端弹出，与右侧的当前值隔了
 * 整行宽度。锚在当前值上，菜单就贴着用户点的那个数值出现。
 *
 * @param label 档位 → 展示文案。菜单项与右侧当前值共用它，避免两处各写一份而漂移。
 * @param optionSummary 可选的档位副标题（如"默认"标注）。返回 null 则该项不显示副标题。
 */
@Composable
fun <T> YanamixDropdownSelectRow(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    optionSummary: (T) -> String? = { null },
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = label(selected)
    val stateDesc = appStringResource(
        if (expanded) AppStrings.a11y_state_value_expanded else AppStrings.a11y_state_value_collapsed,
        selectedLabel,
    )
    YanamixSettingsRow(
        title = title,
        summary = summary,
        enabled = enabled,
        onClick = { expanded = true },
        role = Role.DropdownList,
        stateDescription = stateDesc,
        trailingContent = {
            // 这个 Box 即菜单锚点：它只包住「当前值 + 箭头」，尺寸随内容，故菜单贴着数值弹出。
            // Popup 不参与 Box 的布局测量，不会把行撑宽。
            Box {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = selectedLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(spacingXS))
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                YanamixDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    options.forEach { option ->
                        val isSelected = option == selected
                        YanamixDropdownMenuItem(
                            text = label(option),
                            subtitle = optionSummary(option),
                            selected = isSelected,
                            onClick = {
                                expanded = false
                                onSelected(option)
                            },
                            textColor = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            // 勾选标记占位恒定：未选中项放等尺寸空白，避免选中项文字左移抖动。
                            leadingIcon = {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                } else {
                                    Spacer(Modifier.size(SelectionCheckSlotSize))
                                }
                            },
                        )
                    }
                }
            }
        },
        containerColor = containerColor,
        contentColor = contentColor,
        contentPadding = contentPadding,
        modifier = modifier,
    )
}

// 勾选标记的占位尺寸 = M3 图标尺寸，使未选中项的文字与选中项对齐。
private val SelectionCheckSlotSize = 24.dp
