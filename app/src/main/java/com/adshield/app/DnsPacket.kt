package com.adshield.app

/** Pembantu kecil untuk membaca pertanyaan DNS dan membuat jawaban "domain tidak ada" (NXDOMAIN). */
object DnsPacket {

    class Question(val name: String, val endOffset: Int)

    /**
     * Membaca pertanyaan pertama dari paket DNS yang dimulai di [off] sepanjang [len] byte.
     * [Question.endOffset] adalah posisi akhir bagian pertanyaan, dihitung dari awal paket DNS.
     */
    fun parseQuestion(buf: ByteArray, off: Int, len: Int): Question? {
        if (len < 12) return null
        val qdCount = ((buf[off + 4].toInt() and 0xFF) shl 8) or (buf[off + 5].toInt() and 0xFF)
        if (qdCount < 1) return null

        val end = off + len
        var pos = off + 12
        val name = StringBuilder()
        while (true) {
            if (pos >= end) return null
            val l = buf[pos].toInt() and 0xFF
            if (l == 0) {
                pos++
                break
            }
            if (l and 0xC0 != 0) return null // kompresi tidak dipakai di bagian pertanyaan
            if (pos + 1 + l > end) return null
            if (name.isNotEmpty()) name.append('.')
            for (i in 0 until l) name.append((buf[pos + 1 + i].toInt() and 0xFF).toChar())
            pos += 1 + l
        }
        if (pos + 4 > end) return null // QTYPE + QCLASS
        return Question(name.toString(), (pos + 4) - off)
    }

    /** Kode hasil (RCODE) dari jawaban DNS: 0 = berhasil, 2 = SERVFAIL, 3 = NXDOMAIN, 5 = REFUSED. */
    fun rcode(resp: ByteArray): Int = if (resp.size < 4) -1 else resp[3].toInt() and 0x0F

    /**
     * True kalau jawaban berisi alamat A/AAAA dan semuanya 0.0.0.0 atau ::
     * (cara umum DNS pemblokir iklan menandai domain terblokir).
     */
    fun isNullAnswer(resp: ByteArray): Boolean {
        if (resp.size < 12) return false
        val qd = u16(resp, 4)
        val an = u16(resp, 6)
        if (an == 0) return false
        var pos = 12
        repeat(qd) {
            pos = skipName(resp, pos)
            if (pos < 0) return false
            pos += 4 // QTYPE + QCLASS
        }
        var sawAddress = false
        repeat(an) {
            pos = skipName(resp, pos)
            if (pos < 0 || pos + 10 > resp.size) return false
            val type = u16(resp, pos)
            val rdLen = u16(resp, pos + 8)
            pos += 10
            if (pos + rdLen > resp.size) return false
            if (type == 1 || type == 28) {
                sawAddress = true
                for (i in 0 until rdLen) {
                    if (resp[pos + i].toInt() != 0) return false
                }
            }
            pos += rdLen
        }
        return sawAddress
    }

    /** Lewati satu nama domain (termasuk yang terkompresi). Mengembalikan posisi sesudahnya, atau -1. */
    private fun skipName(b: ByteArray, start: Int): Int {
        var pos = start
        while (pos < b.size) {
            val l = b[pos].toInt() and 0xFF
            if (l == 0) return pos + 1
            if ((l and 0xC0) == 0xC0) return pos + 2
            pos += 1 + l
        }
        return -1
    }

    private fun u16(b: ByteArray, i: Int): Int =
        ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    /** Jawaban NXDOMAIN: salin header + pertanyaan, tandai sebagai respons, tanpa record jawaban. */
    fun buildNxDomain(buf: ByteArray, off: Int, question: Question): ByteArray {
        val out = buf.copyOfRange(off, off + question.endOffset)
        val rd = out[2].toInt() and 0x01
        out[2] = (0x80 or rd).toByte()   // QR=1, opcode=0, AA=0, TC=0, RD disalin
        out[3] = 0x83.toByte()           // RA=1, RCODE=3 (NXDOMAIN)
        out[4] = 0; out[5] = 1           // QDCOUNT = 1
        for (i in 6..11) out[i] = 0      // ANCOUNT, NSCOUNT, ARCOUNT = 0
        return out
    }
}
