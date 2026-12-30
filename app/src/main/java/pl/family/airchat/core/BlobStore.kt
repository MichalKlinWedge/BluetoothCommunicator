package pl.family.airchat.core

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/** Zaszyfrowane zdjęcia na dysku; nazwa pliku to SHA-256 zawartości. Niepełne mają końcówkę .part. */
class BlobStore(private val dir: File) {
    init { dir.mkdirs() }

    private fun file(id: String) = File(dir, id)
    private fun part(id: String) = File(dir, "$id.part")

    fun has(id: String) = file(id).isFile
    fun size(id: String) = file(id).length().toInt()
    fun partSize(id: String) = part(id).length().toInt()
    fun bytes(id: String): ByteArray = file(id).readBytes()

    fun put(data: ByteArray): String {
        val id = Crypto.hex(Crypto.sha256(data))
        val tmp = File(dir, "$id.tmp")
        tmp.writeBytes(data)
        check(tmp.renameTo(file(id)) || has(id)) { "Nie udało się zapisać zdjęcia" }
        return id
    }

    fun read(id: String, offset: Int, length: Int): ByteArray = RandomAccessFile(file(id), "r").use {
        it.seek(offset.toLong())
        ByteArray(minOf(length, (it.length() - offset).toInt())).also(it::readFully)
    }

    fun append(id: String, data: ByteArray) = FileOutputStream(part(id), true).use { it.write(data) }

    /** Sprawdza sumę kontrolną; przy błędzie usuwa plik, żeby pobrać go od nowa. */
    fun finish(id: String): Boolean {
        val ok = Crypto.hex(Crypto.sha256(part(id).readBytes())) == id
        if (ok) part(id).renameTo(file(id)) else part(id).delete()
        return ok && has(id)
    }

    fun dropPart(id: String) { part(id).delete() }
}
