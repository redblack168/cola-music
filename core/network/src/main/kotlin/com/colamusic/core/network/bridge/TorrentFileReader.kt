package com.colamusic.core.network.bridge

import com.colamusic.core.common.Outcome
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Bounded reader for user-selected `.torrent` files imported via Android's system OpenDocument picker.
 *
 * Enforces a strict 4 MiB ceiling while streaming so oversized files are rejected without
 * exhausting memory, checks basic bencode dictionary framing, and never logs or echoes bytes.
 */
object TorrentFileReader {
    const val MAX_TORRENT_BYTES: Int = 4 * 1024 * 1024 // 4 MiB

    fun readBounded(input: InputStream, maxBytes: Int = MAX_TORRENT_BYTES): Outcome<ByteArray> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                return Outcome.Failure(
                    IllegalArgumentException("torrent exceeds limit"),
                    "种子文件超过 4 MiB 上限，已取消导入",
                )
            }
            out.write(buf, 0, read)
        }
        val bytes = out.toByteArray()
        if (bytes.isEmpty()) {
            return Outcome.Failure(
                IllegalArgumentException("empty torrent"),
                "所选种子文件为空",
            )
        }
        // Valid BitTorrent metainfo files are bencoded dictionaries beginning with 'd' and ending with 'e'.
        if (bytes.first() != 'd'.code.toByte() || bytes.last() != 'e'.code.toByte()) {
            return Outcome.Failure(
                IllegalArgumentException("invalid torrent framing"),
                "所选文件不是有效的 .torrent 种子文件",
            )
        }
        return Outcome.Success(bytes)
    }
}
