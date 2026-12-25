package app.watchhome

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

private const val RES_VERSION = "1"
private val COLOR_ON = 0xFF6E4BE8.toInt()
private val COLOR_OFF = 0xFF2B2B30.toInt()
private val COLOR_ERROR = 0xFFFF8A80.toInt()
private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val COLOR_WHITE = 0xFFFFFFFF.toInt()
private val COLOR_ON_SUB = 0xFFE0D6FF.toInt()
private val COLOR_OFF_SUB = 0xFF9A9AA0.toInt()

/** Плитка «Избранное»: до 4 карточек, 2 в ряд. Нажатие на карточку включает/выключает устройство. */
class FavoritesTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> = scope.future {
        val params = requestParams.deviceConfiguration
        val clicked = requestParams.currentState.lastClickableId
        val ctx = applicationContext
        val favIds = Prefs.favorites(ctx)

        if (clicked.isNotEmpty() && Prefs.consumeClick(ctx, clicked)) {
            handleClick(ctx, clicked.substringAfter('|'))
        } else if (Prefs.loadCache(ctx).isNotEmpty()) {
            refreshInBackground(ctx, favIds)
        }

        val layout = try {
            var devices = Prefs.loadCache(ctx)
            if (devices.isEmpty()) devices = YandexApi.fetchHome(ctx).devices
            buildLayout(
                params,
                devices.filter { it.id in favIds }.take(MAX_FAVORITES),
                Prefs.bumpSeq(ctx),
                Prefs.tileError(ctx),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Карточек нет вовсе: нажатие в любом месте повторяет запрос.
            retry(e.message ?: "Ошибка", Prefs.bumpSeq(ctx))
        }

        TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            .setFreshnessIntervalMillis(60_000L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .build()
    }

    private suspend fun handleClick(ctx: Context, id: String) {
        val d = Prefs.loadCache(ctx).firstOrNull { it.id == id } ?: return
        try {
            YandexApi.setOn(ctx, d, !d.on, quick = true)
            Prefs.setTileError(ctx, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Prefs.setTileError(ctx, e.message ?: "Ошибка")
        }
    }

    private fun retry(message: String, seq: Long): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId("$seq|retry")
                            .setOnClick(ActionBuilders.LoadAction.Builder().build())
                            .build()
                    )
                    .build()
            )
            .addContent(txt("$message\nНажми, чтобы повторить", 12f, COLOR_WHITE, 5))
            .build()

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> = scope.future {
        ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Плитка рисуется из кэша, свежие данные подтягиваются в фоне. */
    private fun refreshInBackground(ctx: Context, favIds: Set<String>) {
        // Свой scope: запрос не должен обрываться, когда система отвязывает сервис.
        background.launch {
            try {
                fun key(l: List<Device>) =
                    l.filter { it.id in favIds }.map { Triple(it.id, it.name, it.on) }
                val before = key(Prefs.loadCache(ctx))
                if (key(YandexApi.fetchHome(ctx).devices) != before) {
                    getUpdater(ctx).requestUpdate(FavoritesTileService::class.java)
                }
            } catch (e: Exception) {
                // нет сети: остаёмся на кэше
            }
        }
    }

    private fun txt(
        text: String, size: Float, color: Int, lines: Int = 1,
    ): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Text.Builder()
            .setText(text)
            .setMaxLines(lines)
            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .build()
            )
            .build()

    private fun centered(content: LayoutElementBuilders.LayoutElement): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(content)
            .build()

    private fun spacerW(w: Float): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Spacer.Builder().setWidth(dp(w)).build()

    private fun spacerH(h: Float): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Spacer.Builder().setHeight(dp(h)).build()

    private fun card(d: Device, seq: Long, w: Float, h: Float): LayoutElementBuilders.LayoutElement {
        val clickable = ModifiersBuilders.Clickable.Builder()
            .setId("$seq|${d.id}")
            .setOnClick(ActionBuilders.LoadAction.Builder().build())
            .build()
        val modifiers = ModifiersBuilders.Modifiers.Builder()
            .setBackground(
                ModifiersBuilders.Background.Builder()
                    .setColor(argb(if (d.on) COLOR_ON else COLOR_OFF))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(18f)).build())
                    .build()
            )
            .setPadding(ModifiersBuilders.Padding.Builder().setAll(dp(8f)).build())
            .setClickable(clickable)
            .build()
        val content = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
            .addContent(txt(iconFor(d.type), 18f, COLOR_WHITE))
            .addContent(txt(d.name, 11f, COLOR_WHITE))
            .addContent(
                txt(statusText(d), 10f, if (d.on) COLOR_ON_SUB else COLOR_OFF_SUB)
            )
            .build()
        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(w))
            .setHeight(dp(h))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(modifiers)
            .addContent(content)
            .build()
    }

    private fun buildLayout(
        params: DeviceParameters,
        devices: List<Device>,
        seq: Long,
        error: String?,
    ): LayoutElementBuilders.LayoutElement {
        if (devices.isEmpty()) {
            return centered(txt("Добавь избранное в приложении «Дом»", 12f, COLOR_WHITE, 4))
        }
        val gap = 6f
        val w = params.screenWidthDp * 0.35f
        val h = w * 0.9f
        val column = LayoutElementBuilders.Column.Builder()
        if (error != null) column.addContent(txt(error, 10f, COLOR_ERROR))
        devices.chunked(2).forEachIndexed { rowIndex, rowDevices ->
            if (rowIndex > 0) column.addContent(spacerH(gap))
            val row = LayoutElementBuilders.Row.Builder()
            rowDevices.forEachIndexed { i, d ->
                if (i > 0) row.addContent(spacerW(gap))
                row.addContent(card(d, seq, w, h))
            }
            if (rowDevices.size == 1) {
                row.addContent(spacerW(gap))
                row.addContent(spacerW(w))
            }
            column.addContent(row.build())
        }
        return centered(column.build())
    }
}
