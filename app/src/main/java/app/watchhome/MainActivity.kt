package app.watchhome

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.tiles.TileService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var resumeCount by mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        resumeCount++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                WatchHomeApp(resumeCount)
            }
        }
    }
}

private val PURPLE = Color(0xFF6E4BE8)
private val DARK = Color(0xFF2B2B30)

private fun refreshTiles(context: Context) {
    runCatching {
        TileService.getUpdater(context).requestUpdate(FavoritesTileService::class.java)
    }
}

@Composable
fun WatchHomeApp(resumeCount: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var home by remember {
        val cached = Prefs.loadCache(context)
        mutableStateOf(
            if (cached.isEmpty()) null else Home(cached, Prefs.loadScenarios(context))
        )
    }
    var busy by remember { mutableStateOf(emptySet<String>()) }
    var reloadJob by remember { mutableStateOf<Job?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var favIds by remember { mutableStateOf(Prefs.favorites(context)) }
    var picking by remember { mutableStateOf(false) }
    val pagerState = rememberPagerState { 3 }

    val reload: () -> Unit = {
        reloadJob?.cancel()
        reloadJob = scope.launch {
            loadError = null
            try {
                home = YandexApi.fetchHome(context)
                refreshTiles(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e.message ?: "Ошибка"
            }
        }
    }

    // Обновляемся при каждом возвращении на экран.
    LaunchedEffect(resumeCount) { reload() }

    val toggle: (Device) -> Unit = { d ->
        if (d.id !in busy) {
            busy = busy + d.id
            scope.launch {
                try {
                    val target = !d.on
                    YandexApi.setOn(context, d, target)
                    home = home?.let { h ->
                        h.copy(devices = h.devices.map { if (it.id == d.id) it.copy(on = target) else it })
                    }
                    refreshTiles(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context, e.message ?: "Ошибка", Toast.LENGTH_SHORT).show()
                } finally {
                    busy = busy - d.id
                }
            }
        }
    }

    BackHandler(enabled = picking) { picking = false }

    Scaffold {
        val h = home
        val err = loadError
        when {
            h == null && err != null -> ErrorScreen(err, reload)
            h == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            picking -> PickerScreen(h, favIds) { ids ->
                favIds = ids
                Prefs.setFavorites(context, ids)
                refreshTiles(context)
                picking = false
            }
            else -> HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                ScalingLazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item {
                        Tabs(pagerState.currentPage) { i ->
                            scope.launch { pagerState.animateScrollToPage(i) }
                        }
                    }
                    // Есть кэш, но обновить не вышло: говорим об этом на любой вкладке.
                    loadError?.let { msg ->
                        item {
                            Chip(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = reload,
                                label = { Text(msg, maxLines = 2) },
                                secondaryLabel = { Text("Повторить") },
                                colors = ChipDefaults.secondaryChipColors(),
                            )
                        }
                    }
                    when (page) {
                        0 -> {
                            deviceGrid(h.devices) { d, m -> DeviceCard(d, m, busy = d.id in busy) { toggle(d) } }
                            item {
                                Chip(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = reload,
                                    label = { Text("Обновить") },
                                    colors = ChipDefaults.secondaryChipColors(),
                                )
                            }
                        }
                        1 -> {
                            val favs = h.devices.filter { it.id in favIds }
                            if (favs.isEmpty()) {
                                item {
                                    Text(
                                        "Пока пусто. Нажми +",
                                        fontSize = 12.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            deviceGrid(favs) { d, m -> DeviceCard(d, m, busy = d.id in busy) { toggle(d) } }
                            item {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Box(
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(CircleShape)
                                            .background(PURPLE)
                                            .clickable { picking = true },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("+", fontSize = 26.sp)
                                    }
                                }
                            }
                        }
                        else -> {
                            if (h.scenarios.isEmpty()) {
                                item {
                                    Text(
                                        "Сценариев нет",
                                        fontSize = 12.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            items(h.scenarios.size) { i ->
                                val s = h.scenarios[i]
                                Chip(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        scope.launch {
                                            try {
                                                YandexApi.runScenario(context, s.id)
                                                Toast.makeText(context, "Запущено: ${s.name}", Toast.LENGTH_SHORT).show()
                                                delay(2_000) // облаку нужно время
                                                reload()
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Toast.makeText(context, e.message ?: "Ошибка", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    label = { Text(s.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                    colors = ChipDefaults.secondaryChipColors(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tabs(current: Int, onSelect: (Int) -> Unit) {
    val names = listOf("Все", "Избранное", "Сценарии")
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        names.forEachIndexed { i, n ->
            Text(
                n,
                fontSize = 11.sp,
                fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                color = if (i == current) Color.White else Color(0xFF8A8A90),
                modifier = Modifier
                    .clickable { onSelect(i) }
                    .padding(vertical = 4.dp),
            )
        }
    }
}

/** Сетка карточек, 2 в ряд. */
private fun ScalingLazyListScope.deviceGrid(
    devices: List<Device>,
    cell: @Composable (Device, Modifier) -> Unit,
) {
    val rows = devices.chunked(2)
    items(rows.size) { r ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (d in rows[r]) cell(d, Modifier.weight(1f))
            if (rows[r].size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun DeviceCard(
    d: Device,
    modifier: Modifier,
    selected: Boolean? = null,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val active = selected ?: d.on
    Box(
        modifier = modifier
            .heightIn(min = 78.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (active) PURPLE else DARK)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(iconFor(d.type), fontSize = 20.sp)
                if (selected == true) Text("✓", fontSize = 14.sp)
            }
            Column {
                Text(
                    d.name,
                    fontSize = 11.sp,
                    lineHeight = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selected == null) {
                    Text(
                        if (busy) "…" else statusText(d),
                        fontSize = 10.sp,
                        color = if (d.on) Color(0xFFE0D6FF) else Color(0xFF9A9AA0),
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerScreen(home: Home, initial: Set<String>, onSave: (Set<String>) -> Unit) {
    val context = LocalContext.current
    // Удалённые из дома устройства не должны занимать место в избранном.
    var draft by remember {
        mutableStateOf(initial.intersect(home.devices.map { it.id }.toSet()))
    }
    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text(
                "Избранное: ${draft.size} из $MAX_FAVORITES",
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        deviceGrid(home.devices) { d, m ->
            DeviceCard(d, m, selected = d.id in draft) {
                draft = when {
                    d.id in draft -> draft - d.id
                    draft.size < MAX_FAVORITES -> draft + d.id
                    else -> {
                        Toast.makeText(context, "Максимум $MAX_FAVORITES", Toast.LENGTH_SHORT).show()
                        draft
                    }
                }
            }
        }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onSave(draft) },
                label = { Text("Сохранить") },
            )
        }
    }
}

@Composable
private fun ErrorScreen(text: String, onRetry: () -> Unit) {
    ScalingLazyColumn(modifier = Modifier.fillMaxSize()) {
        item { Text("Ошибка", fontWeight = FontWeight.Bold) }
        item { Text(text, fontSize = 12.sp, modifier = Modifier.fillMaxWidth()) }
        item {
            Chip(
                modifier = Modifier.fillMaxWidth(),
                onClick = onRetry,
                label = { Text("Повторить") },
            )
        }
    }
}
