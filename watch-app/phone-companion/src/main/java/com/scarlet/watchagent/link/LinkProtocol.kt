package com.scarlet.watchagent.link

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import org.json.JSONObject
import java.io.OutputStream
import java.util.UUID

/**
 * RFCOMM protocol between the watch (client) and this minimal phone companion
 * (server). It keeps the exact channel UUID and frame format of the retired
 * PixelWeather phone app:
 *
 *  - Service UUID (phone listens, watch connects): UUID_REQUEST.
 *  - Commands are 4 ASCII bytes written by the watch right after connecting.
 *  - Replies are frames on the SAME socket: 4-byte big-endian length + UTF-8 JSON.
 *    (The old UUID_PUSH channel used the identical frame format.)
 *
 * Supported commands:
 *  - LOCQ: one-shot location JSON
 *  - LOCS: location JSON pushed once per second on the same socket until closed
 *  - SLEQ: one Samsung Health sleep JSON
 *  - PING: {"type":"pong"}
 */
object LinkProtocol {
    val UUID_REQUEST: UUID = UUID.fromString("7a1e3d0f-6c2d-4e8b-ad2f-7b3c4e5f6a70")
    const val SERVICE_REQUEST = "WatchAgentLink"

    const val CMD_LOCATION_ONCE = "LOCQ"
    const val CMD_LOCATION_STREAM = "LOCS"
    const val CMD_SLEEP = "SLEQ"
    const val CMD_PING = "PING"
    const val CMD_LENGTH = 4
    const val MAX_FRAME_BYTES = 1 shl 20

    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /** Writes one length-prefixed JSON frame (the old PixelWeather UUID_PUSH format). */
    fun writeFrame(out: OutputStream, payload: JSONObject) {
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_FRAME_BYTES) {
            throw IllegalArgumentException("frame too large: ${bytes.size}")
        }
        val header = byteArrayOf(
            (bytes.size ushr 24).toByte(),
            (bytes.size ushr 16).toByte(),
            (bytes.size ushr 8).toByte(),
            bytes.size.toByte(),
        )
        out.write(header)
        out.write(bytes)
        out.flush()
    }
}
