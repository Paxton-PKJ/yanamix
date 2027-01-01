package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec

@Composable
fun YanamixList(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(LocalAdaptiveLayoutSpec.current.pageHorizontalPadding),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(LocalAdaptiveLayoutSpec.current.itemSpacing),
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

@Composable
fun YanamixMediaRail(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(horizontal = LocalAdaptiveLayoutSpec.current.pageHorizontalPadding),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(LocalAdaptiveLayoutSpec.current.itemSpacing),
    content: LazyListScope.() -> Unit,
) {
    LazyRow(
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

@Composable
fun YanamixMediaGrid(
    columns: GridCells,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(LocalAdaptiveLayoutSpec.current.pageHorizontalPadding),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(LocalAdaptiveLayoutSpec.current.gridSpacing),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(LocalAdaptiveLayoutSpec.current.gridSpacing),
    content: LazyGridScope.() -> Unit,
) {
    LazyVerticalGrid(
        columns = columns,
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}

@Composable
fun YanamixMediaGrid(
    minCellWidth: Dp,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(LocalAdaptiveLayoutSpec.current.pageHorizontalPadding),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(LocalAdaptiveLayoutSpec.current.gridSpacing),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(LocalAdaptiveLayoutSpec.current.gridSpacing),
    content: LazyGridScope.() -> Unit,
) {
    YanamixMediaGrid(
        columns = GridCells.Adaptive(minCellWidth),
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        horizontalArrangement = horizontalArrangement,
        content = content,
    )
}
