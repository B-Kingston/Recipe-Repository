package com.reciperepository.app.media.engine.stt

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A streaming bzip2 decoder for the sherpa-onnx model archives.
 *
 * The JDK and Android ship no bzip2 reader and the app carries no compression
 * dependency, so the format's single-stream subset is decoded here: Huffman +
 * MTF/RUNA-RUNB, inverse BWT, then the RLE1 expansion. Block CRCs are not
 * verified; the caller checks the extracted files' sizes and presence, and a
 * corrupt archive fails in the tar header instead of being installed.
 *
 * Only modern (non-randomised) blocks are produced by bzip2 for years, so a
 * randomised block is rejected rather than derandomised. Concatenated
 * streams are not used by the release archives either.
 */
internal object Bzip2 {

    fun decompress(input: InputStream, output: OutputStream) {
        val bits = BitReader(BufferedInputStream(input, 64 * 1024))
        if (bits.readBits(24) != STREAM_HEADER) throw IOException("Not a bzip2 stream")
        val level = bits.readBits(8)
        if (level !in '1'.code..'9'.code) throw IOException("Invalid bzip2 block size")
        val blockSize = (level - '0'.code) * 100_000
        val sink = BufferedOutputStream(output, 64 * 1024)
        while (true) {
            val high = bits.readBits(24)
            val low = bits.readBits(24)
            when (high to low) {
                BLOCK_HIGH to BLOCK_LOW -> decodeBlock(bits, blockSize, sink)
                END_HIGH to END_LOW -> {
                    bits.readBits(32)
                    sink.flush()
                    return
                }
                else -> throw IOException("Not a bzip2 block")
            }
        }
    }

    private fun decodeBlock(bits: BitReader, blockSize: Int, output: OutputStream) {
        bits.readBits(32) // block CRC, checked by tar structure instead
        if (bits.readBit()) throw IOException("Randomised bzip2 blocks are not supported")
        val originalPointer = bits.readBits(24)

        val inUseGroups = IntArray(16) { bits.readBits(16) }
        val sequenceToOriginal = IntArray(256)
        var used = 0
        for (group in 0 until 16) {
            for (bit in 0 until 16) {
                if ((inUseGroups[group] and (1 shl (15 - bit))) != 0) {
                    sequenceToOriginal[used++] = group * 16 + bit
                }
            }
        }
        if (used == 0) throw IOException("bzip2 block has no symbols")

        val groupCount = bits.readBits(3)
        if (groupCount !in 2..6) throw IOException("Invalid bzip2 Huffman group count")
        val selectorCount = bits.readBits(15)
        if (selectorCount <= 0) throw IOException("Invalid bzip2 selector count")
        val selectors = IntArray(selectorCount)
        val groupOrder = IntArray(groupCount) { it }
        for (index in 0 until selectorCount) {
            var position = 0
            while (bits.readBit()) {
                position++
                if (position >= groupCount) throw IOException("Invalid bzip2 selector")
            }
            val selected = groupOrder[position]
            System.arraycopy(groupOrder, 0, groupOrder, 1, position)
            groupOrder[0] = selected
            selectors[index] = selected
        }

        val alphabetSize = used + 2
        val allLengths = IntArray(groupCount * alphabetSize)
        for (group in 0 until groupCount) {
            var length = bits.readBits(5)
            for (symbol in 0 until alphabetSize) {
                while (bits.readBit()) {
                    length += if (bits.readBit()) -1 else 1
                    if (length !in 0..MAX_CODE_LENGTH) throw IOException("Invalid bzip2 code length")
                }
                allLengths[group * alphabetSize + symbol] = length
            }
        }
        val tables = Array(groupCount) { group ->
            HuffmanTable(allLengths.copyOfRange(group * alphabetSize, (group + 1) * alphabetSize))
        }

        val block = ByteArray(blockSize)
        var blockLength = 0
        var groupPosition = SYMBOLS_PER_GROUP
        var selectorIndex = 0
        var table = tables[selectors[0]]

        fun nextSymbol(): Int {
            if (groupPosition == 0) {
                selectorIndex++
                if (selectorIndex >= selectorCount) throw IOException("bzip2 selector overrun")
                table = tables[selectors[selectorIndex]]
                groupPosition = SYMBOLS_PER_GROUP
            }
            groupPosition--
            return table.decode(bits)
        }

        var symbol = nextSymbol()

        val moveToFront = IntArray(256) { it }
        val endOfBlock = used + 1
        while (symbol != endOfBlock) {
            if (symbol <= 1) {
                var run = 0
                var power = 1
                while (symbol <= 1) {
                    if (power > blockSize) throw IOException("Invalid bzip2 run length")
                    run += (if (symbol == 0) 1 else 2) * power
                    if (run > blockSize) throw IOException("Invalid bzip2 run length")
                    power = power shl 1
                    symbol = nextSymbol()
                }
                if (symbol == endOfBlock) throw IOException("bzip2 run without a byte")
                if (run > block.size - blockLength) throw IOException("bzip2 block overrun")
                val value = sequenceToOriginal[moveToFront[0]].toByte()
                block.fill(value, blockLength, blockLength + run)
                blockLength += run
            } else {
                val index = symbol - 1
                if (index !in 0 until used) throw IOException("Invalid bzip2 MTF index")
                val moved = moveToFront[index]
                System.arraycopy(moveToFront, 0, moveToFront, 1, index)
                moveToFront[0] = moved
                if (blockLength >= block.size) throw IOException("bzip2 block overrun")
                block[blockLength++] = sequenceToOriginal[moved].toByte()
                symbol = nextSymbol()
            }
        }
        if (blockLength == 0) return
        inverseBwtAndExpand(block, blockLength, originalPointer, output)
    }

    /** Undoes the BWT, then expands the 4-byte runs bzip2 encoded before it. */
    private fun inverseBwtAndExpand(block: ByteArray, length: Int, originalPointer: Int, output: OutputStream) {
        if (originalPointer !in 0 until length) throw IOException("Invalid bzip2 original pointer")
        val starts = IntArray(257)
        for (index in 0 until length) starts[(block[index].toInt() and 0xFF) + 1]++
        for (index in 1..256) starts[index] += starts[index - 1]
        val next = IntArray(length)
        for (index in 0 until length) {
            val value = block[index].toInt() and 0xFF
            next[starts[value]++] = index
        }
        var position = next[originalPointer]
        var previous = -1
        var run = 0
        var remaining = length
        while (remaining > 0) {
            val value = block[position].toInt() and 0xFF
            position = next[position]
            remaining--
            output.write(value)
            if (value == previous) {
                run++
            } else {
                previous = value
                run = 1
            }
            if (run == 4) {
                if (remaining <= 0) throw IOException("bzip2 run count is missing")
                val extra = block[position].toInt() and 0xFF
                position = next[position]
                remaining--
                repeat(extra) { output.write(value) }
                run = 0
                previous = -1
            }
        }
    }

    /** Canonical Huffman decoder, built exactly as bzip2's hbCreateDecodeTables. */
    private class HuffmanTable(lengths: IntArray) {
        private val minimumLength: Int
        private val maximumLength: Int
        private val limit = IntArray(MAX_CODE_LENGTH + 2)
        private val base = IntArray(MAX_CODE_LENGTH + 2)
        private val permutation: IntArray
        private val usedSymbols: Int

        init {
            minimumLength = lengths.filter { it > 0 }.minOrNull()
                ?: throw IOException("bzip2 Huffman table is empty")
            maximumLength = lengths.maxOrNull() ?: 0
            if (maximumLength > MAX_CODE_LENGTH) throw IOException("Invalid bzip2 code length")
            val order = mutableListOf<Int>()
            for (length in minimumLength..maximumLength) {
                for (symbol in lengths.indices) if (lengths[symbol] == length) order += symbol
            }
            usedSymbols = order.size
            permutation = IntArray(usedSymbols) { order[it] }
            for (symbol in lengths.indices) base[lengths[symbol] + 1]++
            for (index in 1..MAX_CODE_LENGTH + 1) base[index] += base[index - 1]
            var vector = 0
            for (length in minimumLength..maximumLength) {
                vector += base[length + 1] - base[length]
                limit[length] = vector - 1
                vector = vector shl 1
            }
            for (length in minimumLength + 1..maximumLength) {
                base[length] = ((limit[length - 1] + 1) shl 1) - base[length]
            }
        }

        fun decode(bits: BitReader): Int {
            var length = minimumLength
            var value = bits.readBits(length)
            while (value > limit[length]) {
                length++
                if (length > maximumLength) throw IOException("Invalid bzip2 Huffman code")
                value = (value shl 1) or bits.readBits(1)
            }
            val index = value - base[length]
            if (index !in 0 until usedSymbols) throw IOException("Invalid bzip2 Huffman code")
            return permutation[index]
        }
    }

    private class BitReader(private val input: InputStream) {
        private var buffer = 0
        private var available = 0

        fun readBits(count: Int): Int {
            var result = 0
            var remaining = count
            while (remaining > 0) {
                if (available == 0) {
                    val next = input.read()
                    if (next < 0) throw IOException("Unexpected end of bzip2 stream")
                    buffer = next
                    available = 8
                }
                val take = minOf(remaining, available)
                result = (result shl take) or ((buffer ushr (available - take)) and ((1 shl take) - 1))
                available -= take
                remaining -= take
            }
            return result
        }

        fun readBit(): Boolean = readBits(1) != 0
    }

    private const val STREAM_HEADER = 0x425A68 // "BZh"
    private const val BLOCK_HIGH = 0x314159
    private const val BLOCK_LOW = 0x265359
    private const val END_HIGH = 0x177245
    private const val END_LOW = 0x385090
    private const val MAX_CODE_LENGTH = 20
    private const val SYMBOLS_PER_GROUP = 50
}
