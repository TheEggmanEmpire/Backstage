package com.eggman.backstage.tools

import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.media.MediaAction
import com.eggman.backstage.media.NowPlaying
import com.eggman.backstage.media.OtherPlayers
import com.eggman.backstage.media.OwnPlayer
import com.eggman.backstage.media.PhotoLibrary
import com.eggman.backstage.media.StreamAddress
import com.eggman.backstage.media.Transcript
import com.eggman.backstage.media.oneLine
import java.util.Locale

class MediaPlayTool(
    private val player: () -> OwnPlayer?,
    private val library: () -> PhotoLibrary?,
    private val files: (ToolContext) -> AgentFiles,
    private val resolve: (String, List<String>?) -> String = { url, words -> StreamAddress.resolve(url, words) },
) : Tool {
    override val name = "media_play"
    override val description = "Play the sound of an audio or video file in the background. The phone shows a notification with pause and stop. " +
        "Give exactly one of name, id or url. It replaces what this tool played before."
    override val schema = Schema.obj(
        "name" to Schema.str("File of this chat (files_list)"), "id" to Schema.int("Video id from photos_list"),
        "url" to Schema.str("https address of an audio file or stream"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val offered: Boolean get() = runCatching { player() != null }.getOrDefault(false)

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val own = player() ?: return ToolResult.error("Playback is not available here.")
        if (listOf("name", "id", "url").count(args::has) != 1) throw ToolArgumentException("give exactly one of name, id or url")
        return MediaToolSupport.io {
            val (address, title) = when {
                args.has("name") -> files(ctx).get(args.string("name")).let { it.toURI().toString() to it.name }
                args.has("url") -> resolve(args.string("url"), ctx.userWords).let { it to it.substringBefore('?').removePrefix("https://") }
                else -> {
                    val lib = library()?.takeIf { it.allowed } ?: return@io ToolResult.error("Backstage may not see the phone's videos. Use name or url.")
                    val id = args.json.get("id").toString().toLongOrNull() ?: throw ToolArgumentException("id must be a number from photos_list")
                    val item = lib.find(listOf(id)).firstOrNull() ?: return@io ToolResult.error("No video with id $id. photos_list shows the current ids.")
                    if (!item.video) return@io ToolResult.error("“${oneLine(item.name)}” is a photo. photo_view shows it.")
                    lib.address(item) to item.name
                }
            }
            val now = own.play(address, oneLine(title).take(200))
            ToolResult("Playing “${now.title}”" + (if (now.durationMs > 0) " (${Transcript.time(now.durationMs)})" else "") +
                ". media_control pauses, seeks and stops it.")
        }
    }
}

/** [player] is null in a build without [MediaPlayTool]: then only the players of other apps are controlled. */
class MediaControlTool(private val player: (() -> OwnPlayer?)?, private val others: () -> OtherPlayers?) : Tool {
    override val name = "media_control"
    override val description = if (player == null) "Control the music and video players of other apps."
    else "Control playback: the sound media_play started, or the music and video players of other apps."
    override val schema = Schema.obj(
        *listOfNotNull(
            "action" to Schema.enum("What to do", "pause", "resume", "stop", "seek", "next", "previous", "status"),
            "seconds" to Schema.num("For seek: position from the start"),
            if (player == null) null else "player" to Schema.enum("own: what media_play plays; other: another app. Default: own when it has something loaded, else other", "own", "other"),
            "app" to Schema.str((if (player == null) "Name" else "For other: name") + " of the app, when several play"),
        ).toTypedArray(),
        required = listOf("action"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val offered: Boolean get() = runCatching { (player ?: others)() != null }.getOrDefault(false)

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val own = player?.invoke()
        val other = others()
        if (other == null || (own == null && player != null)) return ToolResult.error("Playback is not available here.")
        val name = args.string("action").lowercase(Locale.ROOT)
        if (name == "status") return status(own, other)
        val action = MediaAction.entries.firstOrNull { it.name.equals(name, true) } ?: throw ToolArgumentException("unknown action '${name.take(40)}'")
        val seconds = args.optDouble("seconds")
        if (action == MediaAction.SEEK && (seconds == null || !(seconds >= 0 && seconds < 1_000_000))) throw ToolArgumentException("seek needs seconds, 0 or more")
        val position = ((seconds ?: 0.0) * 1000).toLong()
        val app = args.optString("app")?.trim()
        if (own == null) return other(other, action, position, app)
        val useOwn = when (args.optString("player")?.lowercase(Locale.ROOT)) {
            "own" -> true
            "other" -> false
            null -> app == null && own.now() != null
            else -> throw ToolArgumentException("player must be own or other")
        }
        return if (useOwn) own(own, action, position) else other(other, action, position, app)
    }

    private suspend fun own(player: OwnPlayer, action: MediaAction, positionMs: Long): ToolResult {
        val before = player.now() ?: return ToolResult.error("media_play has nothing loaded.")
        when (action) {
            MediaAction.PAUSE -> player.pause()
            MediaAction.RESUME -> player.resume()
            MediaAction.SEEK -> {
                if (before.durationMs <= 0) return ToolResult.error("A live stream has no positions to go to.")
                if (positionMs > before.durationMs) throw ToolArgumentException("the sound is only ${before.durationMs / 1000} s long")
                player.seek(positionMs)
            }
            MediaAction.STOP -> { player.stop(); return ToolResult("Stopped “${before.title}”.") }
            MediaAction.NEXT, MediaAction.PREVIOUS -> return ToolResult.error("media_play plays one sound, there is no list. Use player \"other\" for another app.")
        }
        val now = player.now() ?: return ToolResult("“${before.title}” has ended.")
        if (action == MediaAction.RESUME && !now.playing) return ToolResult.error("Another app needs the sound right now. Try again later.")
        return ToolResult(line(now))
    }

    private fun other(players: OtherPlayers, action: MediaAction, positionMs: Long, app: String?): ToolResult {
        val list = players.list()
        if (list == null) {
            if (app != null || action == MediaAction.SEEK)
                return ToolResult.error("This needs notification access, so that Backstage can see the players of other apps. The user can allow it in Android's settings under Notification access.")
            return if (players.press(action)) ToolResult("Sent “${action.name.lowercase()}” to the app that played last. Whether it reacted cannot be seen without notification access.")
            else ToolResult.error("The media button could not be sent.")
        }
        if (list.isEmpty()) {
            // An app that was stopped may still start again when the play button is pressed.
            if (action == MediaAction.RESUME && app == null && players.press(action)) return ToolResult("No app has a player open. Sent “play” to the app that played last.")
            return ToolResult.error("No other app has a player open.")
        }
        return if (players.act(app, action, positionMs)) ToolResult("Done: ${action.name.lowercase()} in ${app?.let(::oneLine) ?: list.first().app}.")
        else ToolResult.error("That did not work. Open players: ${list.joinToString { it.app.orEmpty() }}.")
    }

    private suspend fun status(own: OwnPlayer?, other: OtherPlayers): ToolResult {
        val lines = ArrayList<String>()
        own?.now()?.let { lines += "own: ${line(it)}" }
        val list = other.list()
        list?.forEach { lines += "${it.app}: ${line(it)}" }
        if (list == null) lines += "Players of other apps are not visible without notification access."
        return ToolResult(lines.ifEmpty { listOf("Nothing is playing.") }.joinToString("\n").take(MediaToolSupport.MAX_TEXT))
    }

    private fun line(p: NowPlaying): String = (if (p.playing) "playing" else "paused") + " “${oneLine(p.title)}”" +
        (if (p.artist.isBlank()) "" else " by ${oneLine(p.artist)}") + " at ${Transcript.time(p.positionMs)}" +
        if (p.durationMs > 0) " of ${Transcript.time(p.durationMs)}" else ""
}
