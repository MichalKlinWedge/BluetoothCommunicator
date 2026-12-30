package pl.family.airchat.core

/** Kolejka wysyłania jednego połączenia: tekst i sterowanie zawsze wyprzedzają fragmenty zdjęć. */
internal class Outbox(private val blobs: BlobStore, private val onProgress: (id: String, percent: Int?) -> Unit) {
    private class Job(val id: String, var offset: Int, val size: Int)

    private val lock = Object()
    private val control = ArrayDeque<Frame>()
    private val jobs = ArrayDeque<Job>()
    private var closed = false

    fun add(frame: Frame) = synchronized(lock) { control += frame; lock.notifyAll() }

    fun addBlob(id: String, offset: Int) = synchronized(lock) {
        jobs.removeAll { it.id == id }
        if (blobs.has(id) && offset in 0 until blobs.size(id)) jobs += Job(id, offset, blobs.size(id))
        lock.notifyAll()
    }

    fun cancelBlob(id: String) {
        val removed = synchronized(lock) { jobs.removeAll { it.id == id } }
        if (removed) onProgress(id, null)
    }

    fun close() {
        val left = synchronized(lock) {
            closed = true
            lock.notifyAll()
            jobs.map { it.id }.also { jobs.clear() }
        }
        left.forEach { onProgress(it, null) }
    }

    /** Czeka na następną ramkę; null po zamknięciu. */
    fun take(): Frame? {
        val job = synchronized(lock) {
            while (true) {
                if (closed) return null
                control.removeFirstOrNull()?.let { return it }
                if (jobs.isNotEmpty()) break
                lock.wait()
            }
            jobs.first()
        }
        val data = blobs.read(job.id, job.offset, CHUNK)
        val frame = Frame.Chunk(job.id, job.offset, data)
        job.offset += data.size
        val done = job.offset >= job.size
        if (done) synchronized(lock) { jobs.remove(job) }
        onProgress(job.id, if (done) null else (job.offset * 100L / job.size).toInt())
        return frame
    }

    private companion object { const val CHUNK = 16 * 1024 }
}
