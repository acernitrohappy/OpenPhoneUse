package com.phoneuse.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/**
 * GOLOS K79: the phone reads ГОЛОС ПК's QR code. The matrix below is what pc/golos-bridge/golos_bridge.py qr_encode
 * draws for this link (test_golos_bridge.py test_a_known_matrix_stays_the_same pins the same matrix by its SHA-256),
 * so this is the bridge's own code read by ZXing exactly as the camera screen reads a frame ([QrFrameReader]).
 */
class QrFrameReaderTest {
    private val link = "golos-pc://pair?a=192.168.0.108:11500&a=172.24.0.1:11500&c=ABCDEFGHJKMNPQRSTUVW&fp=" + "0f".repeat(32) + "&v=1"

    private val matrix = listOf(
        "#######..#.#.......#.#...#.#.##.....##..#.#######",
        "#.....#..##.#.#.#.#.#.#...##.....##.#####.#.....#",
        "#.###.#.#......##.###.#..##.##.##.##...##.#.###.#",
        "#.###.#.#.#.##.#.#.....##.##......#.#..#..#.###.#",
        "#.###.#.###.#...#.###########.#.#....#....#.###.#",
        "#.....#.#..#....##..#.#...#..#.#.####.#...#.....#",
        "#######.#.#.#.#.#.#.#.#.#.#.#.#.#.#.#.#.#.#######",
        "........#..#..###.#####...##..#....#....#........",
        "#.#####..#####...##########..###....#..##.#####..",
        "#.#....####..##.#....#..#..#####.#.##....##....#.",
        "###...##.####.#.##..##..###...###.#.#.##........#",
        "##.......##..##.#..#...#.#.##.#.##.#...#.#.##..##",
        "##.#.####...#.#.###..##.####..#..#..#...####....#",
        "#..###.###..#.##.#.......#.#.##.#....#.#.##.##...",
        ".##.#.#...###...####.####..#.....##.#.####.#.#.##",
        ".#...#.#...#.#.#.##..#..#...#####..#.#...#..#..#.",
        "..#####.######..##..#####..#.....##.#.#.#....####",
        "###..#..##...#..##.#.#.#.#.##.#.##.....#..#.#.##.",
        ".#######.#.#.#.#.#........#..#.#..########....#.#",
        "#...##.#..#.#...###..#.#.#.##.#.##...##.#.#.#....",
        "...#.##.#..#.#...###..#.#.#..###...######.#..####",
        ".####..##..##.#.#..#..#.#..#..#..#..##.#..###.###",
        "###########..##..##.#.######.#....#.#########..##",
        "..#.#...##.#.######..##...##..####.#.##.#...##..#",
        "..###.#.#.####.#.#.####.#.#......#..#.###.#.#.###",
        ".#.##...#..##.........#...#..#####.##...#...#....",
        "#...######....##.#...######...#...#.###.#########",
        "#.#.#..##..##.##..#..##..##.#####..#.#...#.......",
        "#.#..##......###.#.##.##...#.....####.##.####..##",
        ".#...#....###.#.#....#..##.##.##.#.##...#........",
        "##.#########.#...#.#........##..#.#..###..#.#####",
        "#......#.#.##.#..############.#.##......##.#.#.#.",
        "#.#.#.####..#.#...###.#...#...##.#.##..#..#.#.###",
        "#..###......####.....#.##..#.##.....##.#..##..#..",
        "#.#...##.###.#....#.#.#.##.#.....##.#.##.##.##.##",
        "...#...#.#....#...##.##.#...#####.##.......#....#",
        "#..#..##.####.####.#.#..##.#........#..#..#####.#",
        "..#..#..#.#.#..#..##.####.###.#.##...#.##....#.##",
        ".#...##.#.##.####.##.........#.#..###.###.###..##",
        ".###....##...##.###..##..###..#.##.#.....#.#.#.#.",
        "###...#.#.##.####.#########..#.#.#..##.######.#.#",
        "........#####.###.#..##...##.##.##......#...#....",
        "#######..#....##.###.##.#.#...##.##..##.#.#.#.#.#",
        "#.....#.##.##.##..##.##...###.####.....##...##..#",
        "#.###.#.####.##.#.###.######..#..#.##..########.#",
        "#.###.#.###..#.........#...#.###...###.###.###.##",
        "#.###.#.#..##.#.###.##..#..##....##.#.#..###.#...",
        "#.....#..##...####.#.#..##..#####..#.#.#..###...#",
        "#######.##......###.#...#.##.....##.#.##.#.######"
,
    )

    /** The code as a camera frame: [scale] pixels a module, a quiet zone, dark modules dark (or light: [inverted]). */
    private fun frame(scale: Int, quiet: Int = 4, inverted: Boolean = false, background: Int = 255): Triple<ByteArray, Int, Int> {
        val n = matrix.size
        val side = (n + 2 * quiet) * scale
        val out = ByteArray(side * side) { background.toByte() }
        for (y in 0 until side) for (x in 0 until side) {
            val my = y / scale - quiet
            val mx = x / scale - quiet
            val dark = my in 0 until n && mx in 0 until n && matrix[my][mx] == '#'
            val value = if (dark != inverted) 20 else 235
            if (my in 0 until n && mx in 0 until n || !inverted) out[y * side + x] = value.toByte()
        }
        return Triple(out, side, side)
    }

    @Test fun theBridgesQrCodeReadsBackAsItsLink() {
        assertEquals(49, matrix.size) // version 8
        assertTrue(matrix.all { it.length == 49 })
        for (scale in listOf(3, 6, 10)) {
            val (luma, w, h) = frame(scale)
            assertEquals("scale $scale", link, QrFrameReader().read(luma, w, h))
        }
        assertTrue(PcPairLink.parse(link) is PcPairLink.Parsed.Ok)
    }

    @Test fun theConsolesLightOnDarkCodeReadsToo() {
        // golos_bridge.qr_text draws the light modules: on a dark console the code is inverted, quiet zone and all.
        val (luma, w, h) = frame(6, inverted = true, background = 20)
        assertEquals(link, QrFrameReader().read(luma, w, h))
    }

    @Test fun aFrameWithoutACodeIsNull() {
        val reader = QrFrameReader()
        assertNull(reader.read(ByteArray(640 * 480) { 128.toByte() }, 640, 480))
        // The reader is reused frame after frame.
        val (luma, w, h) = frame(5)
        assertEquals(link, reader.read(luma, w, h))
        assertNull(reader.read(ByteArray(64 * 64), 64, 64))
    }

    @Test fun theYPlaneIsTakenWithItsStrides() {
        val w = 5
        val h = 3
        // Rows padded to 8 bytes, the last row only as long as its pixels (as cameras hand it over).
        val padded = ByteArray(8 * (h - 1) + w) { i -> if (i % 8 < w) (10 * (i / 8) + i % 8).toByte() else 99.toByte() }
        val got = QrFrameReader.luma(ByteBuffer.wrap(padded), w, h, rowStride = 8, pixelStride = 1)
        assertEquals((0 until h).flatMap { r -> (0 until w).map { 10 * r + it } }, got.map { it.toInt() })
        val tight = ByteArray(w * h) { it.toByte() }
        assertEquals(tight.toList(), QrFrameReader.luma(ByteBuffer.wrap(tight), w, h, w, 1).toList())
        // Pixels two bytes apart.
        val spaced = ByteArray(2 * w * h) { if (it % 2 == 0) (it / 2).toByte() else 77.toByte() }
        assertEquals(tight.toList(), QrFrameReader.luma(ByteBuffer.wrap(spaced), w, h, 2 * w, 2).toList())
    }
}
