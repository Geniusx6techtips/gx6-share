// GX6 Share — QR code encoder written from the QR specification
// (byte mode, error-correction level M, versions 1-6, fixed mask 0;
// the format information declares the mask, so any mask is valid).
// No third-party code. JVM-testable: tests compare the module matrix
// against a reference encoder for the same inputs.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

object Qr {
    // version -> (total codewords, ec codewords per block, block count, alignment centre)
    private data class Spec(val total: Int, val ecPerBlock: Int, val blocks: Int, val align: Int)
    private val SPECS = mapOf(
        1 to Spec(26, 10, 1, 0),
        2 to Spec(44, 16, 1, 18),
        3 to Spec(70, 26, 1, 22),
        4 to Spec(100, 18, 2, 26),
        5 to Spec(134, 24, 2, 30),
        6 to Spec(172, 16, 4, 34)
    )

    /** Returns module matrix [y][x], true = dark. Null if too long. */
    fun encode(text: String): Array<BooleanArray>? {
        val data = text.toByteArray(Charsets.UTF_8)
        for (version in 1..6) {
            val spec = SPECS.getValue(version)
            val dataCodewords = spec.total - spec.ecPerBlock * spec.blocks
            // byte mode: 4 mode bits + 8 length bits (versions 1-9)
            if (4 + 8 + data.size * 8 > dataCodewords * 8) continue
            return build(version, spec, data, dataCodewords)
        }
        return null
    }

    private fun build(version: Int, spec: Spec, data: ByteArray, dataCodewords: Int): Array<BooleanArray> {
        // --- bit stream ---
        val bits = ArrayList<Boolean>()
        fun push(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1 == 1)
        }
        push(0b0100, 4)
        push(data.size, 8)
        for (b in data) push(b.toInt() and 0xFF, 8)
        val capacity = dataCodewords * 8
        repeat(minOf(4, capacity - bits.size)) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)
        val pads = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (bits.size < capacity) { push(pads[padIdx % 2], 8); padIdx++ }
        val codewords = IntArray(dataCodewords)
        for (i in codewords.indices) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or (if (bits[i * 8 + j]) 1 else 0)
            codewords[i] = v
        }
        // --- split into blocks, Reed-Solomon, interleave ---
        val perBlock = dataCodewords / spec.blocks
        val blocks = (0 until spec.blocks).map { b ->
            codewords.sliceArray(b * perBlock until (b + 1) * perBlock)
        }
        val ecBlocks = blocks.map { reedSolomon(it, spec.ecPerBlock) }
        val final = ArrayList<Int>()
        for (i in 0 until perBlock) for (b in blocks) final.add(b[i])
        for (i in 0 until spec.ecPerBlock) for (b in ecBlocks) final.add(b[i])

        // --- matrix ---
        val size = version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }
        fun set(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y][x] = dark; isFunction[y][x] = true
            }
        }
        // timing
        for (i in 0 until size) { set(i, 6, i % 2 == 0); set(6, i, i % 2 == 0) }
        // finder patterns + separators
        fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                set(cx + dx, cy + dy, dist != 2 && dist != 4)
            }
        }
        finder(3, 3); finder(size - 4, 3); finder(3, size - 4)
        // alignment pattern (versions 2-6 have one)
        if (spec.align > 0) {
            val c = spec.align
            for (dy in -2..2) for (dx in -2..2) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                set(c + dx, c + dy, dist != 1)
            }
        }
        // reserve format info areas
        for (i in 0..5) set(8, i, false)
        set(8, 7, false); set(8, 8, false); set(7, 8, false)
        for (i in 9 until 15) set(14 - i, 8, false)
        for (i in 0 until 8) set(size - 1 - i, 8, false)
        for (i in 8 until 15) set(8, size - 15 + i, false)
        set(8, size - 8, true) // dark module

        // data placement, zigzag from bottom-right, mask 0: (x+y)%2==0 flips
        var bitIdx = 0
        val totalBits = final.size * 8 + if (version == 1) 0 else 7 // remainder bits
        var upward = true
        var x = size - 1
        while (x > 0) {
            if (x == 6) x--
            val ys = if (upward) (size - 1 downTo 0) else (0 until size)
            for (y in ys) {
                for (dx in 0..1) {
                    val xx = x - dx
                    if (!isFunction[y][xx]) {
                        var dark = false
                        if (bitIdx < final.size * 8) {
                            dark = (final[bitIdx / 8] ushr (7 - bitIdx % 8)) and 1 == 1
                        }
                        if ((xx + y) % 2 == 0) dark = !dark
                        modules[y][xx] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            x -= 2
        }
        check(bitIdx >= totalBits - 7) { "data placement overflow" }

        // format information: EC level M = 0b00, mask 0
        val formatData = (0b00 shl 3) or 0
        var rem = formatData
        repeat(10) { rem = (rem shl 1) xor (if (rem ushr 9 != 0) 0x537 else 0) }
        val formatBits = ((formatData shl 10) or rem) xor 0x5412
        fun fbit(i: Int) = (formatBits ushr i) and 1 == 1
        for (i in 0..5) modules[i][8] = fbit(i)
        modules[7][8] = fbit(6)
        modules[8][8] = fbit(7)
        modules[8][7] = fbit(8)
        for (i in 9 until 15) modules[8][14 - i] = fbit(i)
        for (i in 0 until 8) modules[8][size - 1 - i] = fbit(i)
        for (i in 8 until 15) modules[size - 15 + i][8] = fbit(i)
        modules[size - 8][8] = true
        return modules
    }

    // Reed-Solomon over GF(256), primitive polynomial x^8+x^4+x^3+x^2+1.
    private val EXP = IntArray(512)
    private val LOG = IntArray(256)
    init {
        var v = 1
        for (i in 0 until 255) {
            EXP[i] = v; LOG[v] = i
            v = v shl 1
            if (v and 0x100 != 0) v = v xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }
    private fun gfMul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    private fun reedSolomon(data: IntArray, ecCount: Int): IntArray {
        // generator polynomial
        var gen = intArrayOf(1)
        for (i in 0 until ecCount) {
            val next = IntArray(gen.size + 1)
            for (j in gen.indices) {
                next[j] = next[j] xor gfMul(gen[j], EXP[i])
                next[j + 1] = next[j + 1] xor gen[j]
            }
            gen = next
        }
        // gen is in ascending order; synthetic division needs descending
        val divisor = gen.reversedArray()
        val result = IntArray(ecCount)
        for (byte in data) {
            val factor = byte xor result[0]
            System.arraycopy(result, 1, result, 0, ecCount - 1)
            result[ecCount - 1] = 0
            for (i in 0 until ecCount) {
                result[i] = result[i] xor gfMul(divisor[i + 1], factor)
            }
        }
        return result
    }
}
