package cn.olfact.download.m3u8
import java.io.File
object TsRemuxer {
    data class TrackSource(val files: List<File>, val fragmentedMp4: Boolean = false)
    fun remux(files: List<File>, target: File, checkActive: () -> Unit = {}): File = error("Requires Media3 on Android")
    fun remuxTracks(tracks: List<TrackSource>, target: File, checkActive: () -> Unit = {}): File = error("Requires Media3 on Android")
}
