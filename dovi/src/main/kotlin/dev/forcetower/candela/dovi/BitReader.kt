package dev.forcetower.candela.dovi

class BitstreamException(message: String) : RuntimeException(message)

/** MSB-first bit reader over a byte range, with Exp-Golomb helpers (H.26x / Dolby Vision RPU syntax). */
class BitReader(private val data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
    private val endBit: Long = (offset + length).toLong() * 8

    /** Absolute bit position inside [data]. */
    var position: Long = offset.toLong() * 8
        private set

    val bitsLeft: Long get() = endBit - position

    fun readBit(): Int {
        if (position >= endBit) throw BitstreamException("Read past end of bitstream")
        val byte = data[(position ushr 3).toInt()].toInt()
        val bit = (byte shr (7 - (position and 7).toInt())) and 1
        position++
        return bit
    }

    fun readFlag(): Boolean = readBit() == 1

    /** Reads [count] bits (0..64) as an unsigned value. */
    fun readBits(count: Int): Long {
        require(count in 0..64) { "Invalid bit count $count" }
        var value = 0L
        repeat(count) { value = (value shl 1) or readBit().toLong() }
        return value
    }

    fun readInt(count: Int): Int {
        require(count <= 32)
        return readBits(count).toInt()
    }

    /** Reads a two's complement signed value of [count] bits. */
    fun readSigned(count: Int): Int {
        val value = readBits(count)
        val sign = 1L shl (count - 1)
        return ((value xor sign) - sign).toInt()
    }

    /** Unsigned Exp-Golomb, up to 32 leading zero bits (like FFmpeg's get_ue_golomb_long). */
    fun readUe(): Long {
        var leadingZeros = 0
        while (readBit() == 0) {
            leadingZeros++
            if (leadingZeros > 32) throw BitstreamException("Exp-Golomb code too long")
        }
        if (leadingZeros == 0) return 0
        return (1L shl leadingZeros) - 1 + readBits(leadingZeros)
    }

    /** Signed Exp-Golomb. */
    fun readSe(): Long {
        val k = readUe()
        return if (k and 1L == 1L) (k + 1) / 2 else -(k / 2)
    }

    fun skip(count: Long) {
        if (count < 0 || position + count > endBit) throw BitstreamException("Skip past end of bitstream")
        position += count
    }

    fun byteAlign() {
        val remainder = position and 7
        if (remainder != 0L) skip(8 - remainder)
    }
}

/** MSB-first bit writer. */
class BitWriter(initialCapacity: Int = 64) {
    private var buffer = ByteArray(initialCapacity)
    private var bitPosition = 0L

    fun writeBits(value: Long, count: Int) {
        require(count in 0..64)
        for (i in count - 1 downTo 0) writeBit(((value ushr i) and 1L).toInt())
    }

    fun writeBit(bit: Int) {
        val byteIndex = (bitPosition ushr 3).toInt()
        if (byteIndex >= buffer.size) buffer = buffer.copyOf(buffer.size * 2)
        if (bit != 0) {
            buffer[byteIndex] = (buffer[byteIndex].toInt() or (1 shl (7 - (bitPosition and 7).toInt()))).toByte()
        }
        bitPosition++
    }

    fun writeFlag(flag: Boolean) = writeBit(if (flag) 1 else 0)

    /** Pads with zero bits up to the next byte boundary. */
    fun byteAlign() {
        while (bitPosition and 7 != 0L) writeBit(0)
    }

    fun toByteArray(): ByteArray = buffer.copyOf(((bitPosition + 7) ushr 3).toInt())
}
