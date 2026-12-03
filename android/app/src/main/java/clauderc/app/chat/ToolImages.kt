package clauderc.app.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.data.UiStyle
import clauderc.app.protocol.ToolImage
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.pressShrink
import java.util.Base64

/** Opens a picture in the viewer. */
typealias OpenImage = (Viewing) -> Unit

internal class Placed { var coords: LayoutCoordinates? = null }

/** A thumbnail's decoded bitmap, shared by the chat and the viewer. */
@Composable
internal fun rememberThumb(image: ToolImage): ImageBitmap? {
    val thumb = image.thumb ?: return null
    return rememberChatImage("thumb:" + image.id) { Base64.getDecoder().decode(thumb) }
}

/**
 * A picture under its tool row, as small as its thumbnail at most [maxHeight] tall and [widthShare]
 * of the row wide, with a hairline edge so a white screenshot does not melt into the page. Without
 * a thumbnail it is a tile saying 「点开查看」 with the format and size.
 */
@Composable
fun ToolThumb(image: ToolImage, maxHeight: Dp, widthShare: Float, onOpen: OpenImage, modifier: Modifier = Modifier, place: String = image.id) {
    val c = Clauderc.colors
    val placed = remember { Placed() }
    val ui = Clauderc.style
    val corner = if (ui == UiStyle.Plate) 0.dp else 12.dp
    val cornerPx = with(LocalDensity.current) { corner.toPx() }
    val thumbSpots = LocalThumbSpots.current
    val spotSlot = remember { ThumbSpots.Slot() }
    spotSlot.radiusPx = cornerPx
    if (thumbSpots != null) {
        DisposableEffect(thumbSpots, place) {
            thumbSpots.put(place, spotSlot)
            onDispose { thumbSpots.remove(place, spotSlot) }
        }
    }
    val shape = RoundedCornerShape(corner)
    val press = remember { MutableInteractionSource() }
    val edge = if (Clauderc.look.cards) c.ink else c.line
    val hit = pressProgress(press, PressKind.ToolImage).value
    val bitmap = rememberThumb(image)
    val tile = Modifier
        .onPlaced {
            placed.coords = it
            spotSlot.coords = it
        }
        .pressShrink(press, PressKind.ToolImage)
        .clip(shape)
        .background(if (Clauderc.look.cards) c.panel else c.surface)
        .border(if (Clauderc.look.cards) 1.5.dp else 1.dp, if (ui == UiStyle.Ink) lerp(edge, c.fg3, hit) else edge, shape)
        .clickable(press, if (ui == UiStyle.Ink) null else controlPress(PressKind.ToolImage, fill = c.surface, corner = corner), role = Role.Button, onClickLabel = "查看 ${image.name ?: "图片"}") {
            onOpen(Viewing(image, placed.coords?.takeIf { it.isAttached }?.boundsInRoot(), place, fromRadiusPx = cornerPx, bitmap = bitmap))
        }
        .testTag("toolThumb")
    if (image.thumb == null) {
        Column(modifier.then(tile).size(148.dp, 96.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Symbols.Image, contentDescription = null, tint = c.fg3, modifier = Modifier.padding(bottom = 4.dp).size(22.dp))
            Text("点开查看", fontSize = Clauderc.fontSizes.caption, color = c.fg2)
            Text(listOf(imageType(image.mediaType), byteSize(image.size)).joinToString(" · "), fontFamily = MonoFamily, fontSize = 10.5.sp, color = c.fg3)
        }
        return
    }
    val (tw, th) = thumbPixels(image) ?: bitmap?.let { it.width to it.height } ?: (200 to 200)
    val ratio = tw.toFloat() / th
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val w = minOf(tw.dp, maxWidth * widthShare, maxHeight * ratio)
        Box(tile.size(w, w / ratio)) {
            if (bitmap != null) Image(bitmap, contentDescription = image.name ?: "图片", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** What `clauderc show` sent: each picture with its file name under it, on the left like a reply, no command row. */
@Composable
fun ShownImages(images: List<ToolImage>, row: Any, onOpen: OpenImage) {
    val sp = Clauderc.spacing
    Column(Modifier.fillMaxWidth(0.82f).padding(vertical = sp.sp1), verticalArrangement = Arrangement.spacedBy(sp.sp1)) {
        images.forEachIndexed { i, it ->
            ToolThumb(it, 320.dp, 1f, onOpen, place = imagePlace(row, i))
            Text(it.name.orEmpty(), Modifier.padding(horizontal = sp.sp1), fontFamily = MonoFamily, fontSize = 11.sp, color = Clauderc.colors.fg3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * One occurrence in the viewer. [local] holds the base64 original for older user pictures.
 */
class Viewing(
    val image: ToolImage,
    val from: Rect?,
    val place: String = image.id,
    val local: String? = null,
    val fromRadiusPx: Float? = null,
    val bitmap: ImageBitmap? = null,
)
