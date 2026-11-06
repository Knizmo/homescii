package app.homescii

import org.junit.Test
import java.io.File

/** Writes a converted GIF where the desktop harness can show it (only when HS_GIF is set). */
class GifExportTest {
    @Test fun export() {
        val src = System.getenv("HS_GIF") ?: return
        val out = File(System.getenv("HS_OUT") ?: return).apply { mkdirs() }
        val c = GifClip.fromGif(File(src).readBytes(), 120, 1f)
        out.resolve("frames.bin").outputStream().use { c.data.write(it) }
        val pal = c.palette.joinToString(",") { "\"#" + Integer.toHexString((it and 0xFFFFFF) or 0x1000000).substring(1) + "\"" }
        out.resolve("meta.json").writeText(
            """{"id":"g1","piece":"","name":"sunset","category":"my art","cols":${c.data.cols},"rows":${c.data.rows},"cell":1,""" +
                """"fps":${c.fps},"exact":${c.exact},"count":${c.data.count},"palette":[$pal],"ground":"#06070a","speed":1,"source":"image","options":{}}""",
        )
    }
}
