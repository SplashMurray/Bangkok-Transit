package com.splashmurray.bangkoktransit.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Walking metres between nearby stops, worked out ahead of time because there are over 100,000 pairs. */
class Transfers(val feedVersion: String, val to: Array<IntArray>, val metres: Array<IntArray>) {

    fun fits(net: Network, stops: Int) = to.size == stops && feedVersion == net.feedVersion

    fun write(out: OutputStream) = DataOutputStream(out.buffered(1 shl 16)).use { d ->
        d.writeInt(0x424B4B58); d.writeUTF(feedVersion); d.writeInt(to.size)
        for (i in to.indices) {
            d.writeByte(to[i].size)
            for (k in to[i].indices) { d.writeShort(to[i][k]); d.writeShort(metres[i][k]) }
        }
    }

    companion object {
        const val REACH = 400.0          // straight line
        const val LIMIT = 600.0          // on foot

        fun read(input: InputStream) = DataInputStream(input.buffered(1 shl 16)).use { d ->
            require(d.readInt() == 0x424B4B58) { "Not a transfers file" }
            val v = d.readUTF(); val n = d.readInt()
            val to = Array(n) { IntArray(0) }; val m = Array(n) { IntArray(0) }
            for (i in 0 until n) {
                val k = d.readUnsignedByte()
                to[i] = IntArray(k); m[i] = IntArray(k)
                for (j in 0 until k) { to[i][j] = d.readUnsignedShort(); m[i][j] = d.readUnsignedShort() }
            }
            Transfers(v, to, m)
        }
    }
}
