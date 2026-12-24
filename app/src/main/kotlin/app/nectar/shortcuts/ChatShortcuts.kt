package app.nectar.shortcuts

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.nectar.MainActivity
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.media.MediaRef
import app.nectar.ui.components.color
import app.nectar.ui.components.glyph
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Launcher shortcuts for single chats, like Signal and Element X:
 *  - pinned: "Add to home screen" puts a chat icon on the home screen;
 *  - dynamic: chats you open show up when you long-press the app icon;
 *  - share: the same shortcuts are Direct Share targets, so the people you
 *    share with most show at the top of Android's share sheet.
 *
 * Both open [MainActivity] with [MainActivity.ACTION_OPEN_ROOM], the same
 * path a tapped notification takes. The icon is the chat's avatar (or its
 * initial) with the bridge network's badge, as in the chat list.
 */
object ChatShortcuts {

    /** What a shortcut shows and opens. */
    data class Target(
        val roomId: String,
        val name: String,
        val avatarUrl: String?,
        /** The bridge network for the badge; null or Matrix shows none. */
        val network: Network?,
        /** The account the chat is in. */
        val accountId: String,
    )

    fun shortcutId(roomId: String) = "room:$roomId"

    /** The room a shortcut id (e.g. from a Direct Share pick) stands for. */
    fun roomIdOf(shortcutId: String): String? = shortcutId.removePrefix("room:").takeIf { it != shortcutId && it.isNotBlank() }

    /** Matches the share-target in res/xml/share_targets.xml. */
    const val SHARE_CATEGORY = "app.nectar.category.SHARE_TARGET"

    fun canPin(context: Context): Boolean = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    /**
     * Asks the launcher to pin [target]. The launcher shows its own
     * confirmation. False if the launcher can't pin shortcuts.
     */
    suspend fun pin(context: Context, media: MediaLoader, target: Target): Boolean {
        if (!canPin(context)) return false
        val info = build(context, media, target)
        // Keep an existing pinned copy's label and icon current too.
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, info) }
        return ShortcutManagerCompat.requestPinShortcut(context, info, null)
    }

    /**
     * Records [target] as recently used: it moves to the top of the app
     * icon's long-press menu (the oldest drops off), and a pinned copy of it
     * picks up a new name or avatar.
     */
    suspend fun reportOpened(context: Context, media: MediaLoader, target: Target) {
        val info = build(context, media, target)
        try {
            ShortcutManagerCompat.pushDynamicShortcut(context, info)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Rate-limited or the launcher refused; shortcuts are a nicety.
        }
    }

    /**
     * Puts [targets] (best first) at the front of Android's share sheet
     * (Direct Share). They're ordinary chat shortcuts, so they also show in
     * the app icon's long-press menu; the best one ends up on top.
     */
    suspend fun publishShareTargets(context: Context, media: MediaLoader, targets: List<Target>) {
        for (target in targets.asReversed()) {
            val info = build(context, media, target)
            try {
                ShortcutManagerCompat.pushDynamicShortcut(context, info)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Rate-limited or the launcher refused; try again next time.
            }
        }
    }

    /** Tells Android you shared into [roomId], so it ranks that chat higher in the share sheet. */
    fun reportShared(context: Context, roomId: String) {
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, shortcutId(roomId)) }
    }

    /** Sign-out: the long-press menu and share sheet shouldn't keep showing the old account's chats. */
    fun clearRecent(context: Context) {
        runCatching { ShortcutManagerCompat.removeAllDynamicShortcuts(context) }
        runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(context, ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_CACHED).map { it.id }) }
    }

    /**
     * Name, avatar and network for [roomId] the way the chat list shows it:
     * a linked contact's name and picture win over the room's.
     */
    fun describe(session: MatrixSession, roomId: String): Target? {
        val room = session.rooms.state.value.rooms.firstOrNull { it.roomId == roomId } ?: return null
        if (room.isInvite) return null
        val person = session.contacts.state.value.personForRoom(roomId)
        val network = person?.identities?.firstOrNull { roomId in it.roomIds }?.network
            ?: Network.forRoom(room, session.userId)
        return Target(
            roomId = roomId,
            name = person?.name ?: room.name,
            avatarUrl = person?.avatarUrl ?: room.avatarUrl,
            network = network,
            accountId = session.userId,
        )
    }

    private suspend fun build(context: Context, media: MediaLoader, target: Target): ShortcutInfoCompat {
        val icon = renderIcon(context, media, target)
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_ROOM)
            .putExtra(MainActivity.EXTRA_ROOM_ID, target.roomId)
            .putExtra(MainActivity.EXTRA_ACCOUNT_ID, target.accountId)
        return ShortcutInfoCompat.Builder(context, shortcutId(target.roomId))
            .setShortLabel(target.name.ifBlank { "Chat" }.take(SHORT_LABEL_MAX))
            .setLongLabel(target.name.ifBlank { "Chat" })
            .setIcon(IconCompat.createWithAdaptiveBitmap(icon))
            .setIntent(intent)
            .setLongLived(true)
            .setLocusId(LocusIdCompat(target.roomId))
            // Also a Direct Share target: picking it in the share sheet opens this chat.
            .setCategories(setOf(SHARE_CATEGORY))
            .setPerson(Person.Builder().setName(target.name.ifBlank { "Chat" }).setKey(target.roomId).build())
            .build()
    }

    /**
     * An adaptive-icon bitmap: the avatar fills the whole canvas (the
     * launcher masks it to its own shape) and the badge sits inside the
     * safe zone so no mask cuts it off.
     */
    private suspend fun renderIcon(context: Context, media: MediaLoader, target: Target): Bitmap {
        val px = (ADAPTIVE_DP * context.resources.displayMetrics.density).toInt().coerceAtLeast(108)
        val avatar = target.avatarUrl?.let { loadAvatar(media, it, px) }
        return withContext(Dispatchers.Default) {
            val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val size = px.toFloat()
            if (avatar != null) {
                drawCenterCrop(canvas, avatar, px)
            } else {
                canvas.drawColor(tint(target.name))
                val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.DEFAULT_BOLD
                    textSize = size * 0.30f
                }
                val y = size / 2 - (text.descent() + text.ascent()) / 2
                canvas.drawText(initial(target.name), size / 2, y, text)
            }
            target.network?.takeIf { it != Network.Matrix && it != Network.Unknown }?.let { drawBadge(canvas, it, size) }
            bitmap
        }
    }

    private suspend fun loadAvatar(media: MediaLoader, url: String, px: Int): Bitmap? = try {
        val bytes = media.image(MediaRef.fromMxcUrl(url), px, px)
        withContext(Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun drawCenterCrop(canvas: Canvas, src: Bitmap, px: Int) {
        val side = min(src.width, src.height)
        val left = (src.width - side) / 2
        val top = (src.height - side) / 2
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, Rect(left, top, left + side, top + side), RectF(0f, 0f, px.toFloat(), px.toFloat()), paint)
    }

    /**
     * The adaptive safe zone is a circle of radius 33/108 around the centre;
     * the badge (with its ring) stays inside it, bottom-right.
     */
    private fun drawBadge(canvas: Canvas, network: Network, size: Float) {
        val radius = size * 0.075f
        val ring = size * 0.012f
        val cx = size * 0.66f
        val cy = size * 0.66f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        canvas.drawCircle(cx, cy, radius + ring, paint)
        paint.color = network.color.toArgb()
        canvas.drawCircle(cx, cy, radius, paint)
        val glyph = network.glyph
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = radius * when (glyph.length) {
                1 -> 1.15f
                2 -> 0.9f
                else -> 0.65f
            }
        }
        val y = cy - (text.descent() + text.ascent()) / 2
        canvas.drawText(glyph, cx, y, text)
    }

    /** A stable colour per name, so the same chat always gets the same tint. */
    private fun tint(name: String): Int = TINTS[(name.hashCode() and Int.MAX_VALUE) % TINTS.size]

    private fun initial(name: String): String =
        name.trimStart('@', '#', '!', ' ').firstOrNull()?.uppercase() ?: "?"

    private const val ADAPTIVE_DP = 108
    private const val SHORT_LABEL_MAX = 25
    private val TINTS = intArrayOf(
        0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFFEF6C00.toInt(), 0xFF8E24AA.toInt(),
        0xFF1E88E5.toInt(), 0xFFD81B60.toInt(), 0xFF43A047.toInt(), 0xFF6D4C41.toInt(),
    )
}
