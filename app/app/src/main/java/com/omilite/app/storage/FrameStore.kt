package com.omilite.app.storage

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

data class PendingStats(val sessions: Int, val frames: Long)

/**
 * Append-only on-disk queue for one recording.
 *
 * Layout: `<filesDir>/pending/<recordingId>/`
 *   - frames.bin : repeated records `[4B frameIndex LE][2B payloadLength LE][payload]`
 *   - meta.json  : device/name/firmware plus the upload watermark (ackedFrames)
 *
 * The frame index is the App-side frame number inside this recording; it is what the backend
 * receives as the 2 byte little endian sequence number. Files are read back sequentially on open,
 * which also truncates a torn trailing record left behind by a crash.
 */
class FrameStore private constructor(private val dir: File) {

    private val lock = Any()
    private val framesFile = File(dir, FRAMES_FILE)
    private val metaFile = File(dir, META_FILE)
    private val offsets = ArrayList<Long>()
    private val lengths = ArrayList<Int>()
    private var writer: RandomAccessFile? = null
    private var reader: RandomAccessFile? = null
    private var closed = false
    private var appendedSinceMeta = 0
    private var lastAckPersist = 0L

    var recordingId: String = dir.name
        private set
    var deviceName: String = "Omi"
        private set
    var firmware: String = ""
        private set
    var uploadWanted: Boolean = true
        private set
    var active: Boolean = false
        private set
    var createdAtMillis: Long = System.currentTimeMillis()
        private set
    var serverSessionId: String? = null
        private set

    @Volatile
    var ackedFrames: Long = 0L
        private set

    @Volatile
    var totalFrames: Long = 0L
        private set

    val file: File get() = dir

    // ---------------------------------------------------------------- lifecycle

    private fun openFiles() {
        if (!dir.exists() && !dir.mkdirs()) return
        writer = try {
            RandomAccessFile(framesFile, "rw")
        } catch (e: Exception) {
            null
        }
        reader = try {
            RandomAccessFile(framesFile, "r")
        } catch (e: Exception) {
            null
        }
    }

    private fun loadMeta() {
        if (!metaFile.isFile) return
        try {
            val json = JSONObject(metaFile.readText())
            recordingId = json.optString("recording_id", dir.name).ifBlank { dir.name }
            deviceName = json.optString("device_name", "Omi")
            firmware = json.optString("firmware", "")
            createdAtMillis = json.optLong("created_at", System.currentTimeMillis())
            uploadWanted = json.optBoolean("upload_wanted", true)
            active = json.optBoolean("active", false)
            serverSessionId = json.optString("server_session_id", "").ifBlank { null }
            ackedFrames = json.optLong("acked_frames", 0L)
        } catch (e: Exception) {
            // Damaged meta: fall back to defaults, frames.bin is still usable by index.
        }
    }

    private fun loadIndex() {
        synchronized(lock) {
            offsets.clear()
            lengths.clear()
            val localReader = reader ?: return
            val fileLength = framesFile.length()
            var position = 0L
            var count = 0
            try {
                while (position + HEADER_BYTES <= fileLength) {
                    localReader.seek(position)
                    readIntLe(localReader) // stored frame index, informational only
                    val payloadLength = readUnsignedShortLe(localReader)
                    if (payloadLength <= 0 || payloadLength > MAX_FRAME_BYTES) break
                    if (position + HEADER_BYTES + payloadLength > fileLength) break
                    offsets.add(position)
                    lengths.add(payloadLength)
                    position += HEADER_BYTES + payloadLength
                    count++
                }
                if (position < fileLength) {
                    // Torn record at the tail (crash during append): remove it.
                    try {
                        writer?.setLength(position)
                    } catch (e: Exception) {
                        // Ignore.
                    }
                }
            } catch (e: Exception) {
                // Keep whatever was indexed so far.
            }
            totalFrames = count.toLong()
            if (ackedFrames > totalFrames) ackedFrames = totalFrames
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            persistMetaLocked()
            try {
                writer?.close()
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                reader?.close()
            } catch (e: Exception) {
                // Ignore.
            }
            writer = null
            reader = null
        }
    }

    fun delete() {
        close()
        try {
            dir.deleteRecursively()
        } catch (e: Exception) {
            // Ignore.
        }
    }

    fun markActive(value: Boolean) {
        synchronized(lock) {
            active = value
            persistMetaLocked()
        }
    }

    fun markServerSession(sessionId: String) {
        synchronized(lock) {
            serverSessionId = sessionId
            persistMetaLocked()
        }
    }

    // ---------------------------------------------------------------- frames

    /** Appends one reassembled Opus frame. Returns false when the store is closed or the frame is bogus. */
    fun append(frame: ByteArray): Boolean {
        if (frame.isEmpty() || frame.size > MAX_FRAME_BYTES) return false
        synchronized(lock) {
            if (closed) return false
            val localWriter = writer ?: return false
            return try {
                val offset = localWriter.length()
                localWriter.seek(offset)
                writeIntLe(localWriter, offsets.size)
                writeShortLe(localWriter, frame.size)
                localWriter.write(frame)
                offsets.add(offset)
                lengths.add(frame.size)
                totalFrames = offsets.size.toLong()
                appendedSinceMeta++
                if (appendedSinceMeta >= META_PERSIST_EVERY) {
                    appendedSinceMeta = 0
                    persistMetaLocked()
                }
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    fun readFrame(index: Long): ByteArray? {
        synchronized(lock) {
            if (closed || index < 0L || index >= totalFrames) return null
            val localReader = reader ?: return null
            val i = index.toInt()
            return try {
                localReader.seek(offsets[i] + HEADER_BYTES)
                val frame = ByteArray(lengths[i])
                localReader.readFully(frame)
                frame
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * Stores the server upload watermark. [acknowledged] is an App-side frame index: all frames with
     * index < acknowledged are known to be on the server.
     */
    fun updateAcked(acknowledged: Long) {
        synchronized(lock) {
            if (acknowledged <= ackedFrames) return
            val clamped = acknowledged.coerceAtMost(totalFrames)
            ackedFrames = clamped
            val now = System.currentTimeMillis()
            if (now - lastAckPersist >= ACK_PERSIST_INTERVAL_MS || clamped >= totalFrames) {
                lastAckPersist = now
                persistMetaLocked()
            }
        }
    }

    fun pendingFrames(): Long = (totalFrames - ackedFrames).coerceAtLeast(0L)

    // ---------------------------------------------------------------- meta helpers

    private fun persistMetaLocked() {
        try {
            val json = JSONObject()
                .put("recording_id", recordingId)
                .put("device_name", deviceName)
                .put("firmware", firmware)
                .put("created_at", createdAtMillis)
                .put("upload_wanted", uploadWanted)
                .put("active", active)
                .put("server_session_id", serverSessionId ?: "")
                .put("acked_frames", ackedFrames)
                .put("total_frames", totalFrames)
            metaFile.writeText(json.toString())
        } catch (e: Exception) {
            // Disk full or similar: the in-memory queue keeps working.
        }
    }

    private fun readIntLe(file: RandomAccessFile): Int {
        val b0 = file.read()
        val b1 = file.read()
        val b2 = file.read()
        val b3 = file.read()
        if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) return -1
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun readUnsignedShortLe(file: RandomAccessFile): Int {
        val b0 = file.read()
        val b1 = file.read()
        if (b0 < 0 || b1 < 0) return -1
        return b0 or (b1 shl 8)
    }

    private fun writeIntLe(file: RandomAccessFile, value: Int) {
        file.write(value and 0xFF)
        file.write((value ushr 8) and 0xFF)
        file.write((value ushr 16) and 0xFF)
        file.write((value ushr 24) and 0xFF)
    }

    private fun writeShortLe(file: RandomAccessFile, value: Int) {
        file.write(value and 0xFF)
        file.write((value ushr 8) and 0xFF)
    }

    // ---------------------------------------------------------------- static helpers

    companion object {

        private const val FRAMES_FILE = "frames.bin"
        private const val META_FILE = "meta.json"
        private const val HEADER_BYTES = 6
        private const val MAX_FRAME_BYTES = 8192
        private const val META_PERSIST_EVERY = 100
        private const val ACK_PERSIST_INTERVAL_MS = 2_000L

        fun root(context: Context): File = File(context.filesDir, "pending")

        /** Creates a brand new queue directory for a recording that is about to start. */
        fun create(
            context: Context,
            deviceName: String,
            firmware: String,
            uploadWanted: Boolean
        ): FrameStore {
            val recordingId = UUID.randomUUID().toString()
            val dir = File(root(context), recordingId)
            dir.mkdirs()
            val store = FrameStore(dir)
            store.recordingId = recordingId
            store.deviceName = deviceName
            store.firmware = firmware
            store.uploadWanted = uploadWanted
            store.active = true
            store.createdAtMillis = System.currentTimeMillis()
            store.openFiles()
            synchronized(store.lock) { store.persistMetaLocked() }
            return store
        }

        /** Opens an existing queue directory, rebuilding the in-memory index from frames.bin. */
        fun open(context: Context, dir: File): FrameStore? {
            if (!dir.isDirectory) return null
            val store = FrameStore(dir)
            store.loadMeta()
            store.openFiles()
            store.loadIndex()
            return store
        }

        /**
         * Queue directories that still have frames to upload, oldest first. Directories that were
         * being recorded (active = true) are skipped; [recoverStale] clears that flag after a crash.
         */
        fun listPending(context: Context, skipRecordingId: String? = null): List<FrameStore> {
            val dirs = root(context).listFiles()?.filter { it.isDirectory } ?: emptyList()
            val result = ArrayList<FrameStore>()
            for (dir in dirs) {
                if (skipRecordingId != null && dir.name == skipRecordingId) continue
                val store = open(context, dir) ?: continue
                if (!store.uploadWanted || store.active || store.pendingFrames() <= 0L) {
                    store.close()
                    continue
                }
                result.add(store)
            }
            return result.sortedBy { it.createdAtMillis }
        }

        /** Cheap count of pending frames for the UI (reads meta.json only, no index rebuild). */
        fun pendingStats(context: Context, skipRecordingId: String? = null): PendingStats {
            var sessions = 0
            var frames = 0L
            val dirs = root(context).listFiles()?.filter { it.isDirectory } ?: emptyList()
            for (dir in dirs) {
                if (skipRecordingId != null && dir.name == skipRecordingId) continue
                val meta = readMeta(File(dir, META_FILE)) ?: continue
                if (!meta.optBoolean("upload_wanted", true)) continue
                if (meta.optBoolean("active", false)) continue
                val total = meta.optLong("total_frames", 0L)
                val acked = meta.optLong("acked_frames", 0L)
                val pending = (total - acked).coerceAtLeast(0L)
                if (pending > 0L) {
                    sessions++
                    frames += pending
                }
            }
            return PendingStats(sessions, frames)
        }

        /** Clears the "active" marker left behind by a crashed/killed recording process. */
        fun recoverStale(context: Context) {
            val dirs = root(context).listFiles()?.filter { it.isDirectory } ?: emptyList()
            for (dir in dirs) {
                val meta = readMeta(File(dir, META_FILE)) ?: continue
                if (!meta.optBoolean("active", false)) continue
                val store = open(context, dir) ?: continue
                store.markActive(false)
                store.close()
            }
        }

        fun deleteAll(context: Context) {
            try {
                root(context).deleteRecursively()
            } catch (e: Exception) {
                // Ignore.
            }
            root(context).mkdirs()
        }

        private fun readMeta(file: File): JSONObject? =
            try {
                if (file.isFile) JSONObject(file.readText()) else null
            } catch (e: Exception) {
                null
            }
    }
}
