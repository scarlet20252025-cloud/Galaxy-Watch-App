package com.scarlet.watchagent.tile

import android.content.ComponentName
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.scarlet.watchagent.MainActivity

/** One-tap "speak" entry: opens MainActivity with EXTRA_START_VOICE and starts voice listening. */
class VoiceTileService : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val activity = ComponentName(packageName, MainActivity::class.java.name)
        val action = ActionBuilders.launchAction(
            activity,
            mapOf(
                "start_voice" to ActionBuilders.booleanExtra(true),
            ),
        )
        val clickable = ModifiersBuilders.Clickable.Builder()
            .setId("voice_tile")
            .setOnClick(action)
            .build()
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(clickable).build())
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText("说句话")
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder()
                            .setSize(DimensionBuilders.sp(18f))
                            .build(),
                    )
                    .build(),
            )
            .build()
        val layout = LayoutElementBuilders.Layout.Builder().setRoot(root).build()
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion("1")
            .setTileTimeline(
                TimelineBuilders.Timeline.Builder()
                    .addTimelineEntry(TimelineBuilders.TimelineEntry.Builder().setLayout(layout).build())
                    .build(),
            )
            .build()
        return Futures.immediateFuture(tile)
    }
}
