package com.omilite.app.audio

/**
 * Reassembles Omi audio notifications into complete Opus frames.
 *
 * Notification layout: 2 bytes packet counter (little endian, wraps at 65536) + 1 byte fragment
 * index + payload. Fragment index 0 opens a new Opus frame; following fragments continue it.
 *
 * Counter gaps are counted as packet loss. A gap in the middle of a frame invalidates that frame:
 * the partial frame is dropped and the reassembler waits for the next fragment index 0.
 *
 * All methods are synchronised; the consumer coroutine feeds notifications while the service may
 * flush from another thread on disconnect/stop.
 */
class FrameAssembler(private val onFrame: (ByteArray) -> Unit) {

    private companion object {
        const val MAX_FRAME_BYTES = 8192
        const val MAX_COUNTER = 0xFFFF
    }

    private val buffer = java.io.ByteArrayOutputStream(512)
    private var lastPacketNo = -1
    private var currentFrameBytes = 0
    private var droppingCurrentFrame = false

    @Volatile
    var fragmentsReceived: Long = 0L
        private set

    @Volatile
    var framesCompleted: Long = 0L
        private set

    @Volatile
    var packetsLost: Long = 0L
        private set

    @Volatile
    var malformedFragments: Long = 0L
        private set

    @Volatile
    var droppedFrames: Long = 0L
        private set

    fun feed(notification: ByteArray) {
        synchronized(this) {
            if (notification.size <= OmiProtocolHeader.HEADER_BYTES) {
                malformedFragments++
                return
            }
            val packetNo = (notification[0].toInt() and 0xFF) or
                ((notification[1].toInt() and 0xFF) shl 8)
            val fragmentIndex = notification[2].toInt() and 0xFF
            fragmentsReceived++

            val gap = if (lastPacketNo < 0) 0 else (packetNo - lastPacketNo - 1) and MAX_COUNTER
            if (gap in 1..32000) {
                packetsLost += gap.toLong()
                if (buffer.size() > 0) {
                    // The current frame lost a fragment; drop it instead of forwarding corrupt audio.
                    buffer.reset()
                    currentFrameBytes = 0
                    droppingCurrentFrame = true
                    droppedFrames++
                }
            }
            lastPacketNo = packetNo

            val payloadSize = notification.size - OmiProtocolHeader.HEADER_BYTES
            if (fragmentIndex == 0) {
                flushLocked()
                droppingCurrentFrame = false
                buffer.write(notification, OmiProtocolHeader.HEADER_BYTES, payloadSize)
                currentFrameBytes = payloadSize
                if (currentFrameBytes > MAX_FRAME_BYTES) {
                    buffer.reset()
                    currentFrameBytes = 0
                    droppingCurrentFrame = true
                    malformedFragments++
                }
                return
            }

            if (droppingCurrentFrame) {
                malformedFragments++
                return
            }
            if (buffer.size() == 0) {
                // Fragment without a frame head. Happens for the very first notifications after
                // subscribing or after a packet loss; skip it.
                malformedFragments++
                return
            }
            if (currentFrameBytes + payloadSize > MAX_FRAME_BYTES) {
                buffer.reset()
                currentFrameBytes = 0
                droppingCurrentFrame = true
                malformedFragments++
                return
            }
            buffer.write(notification, OmiProtocolHeader.HEADER_BYTES, payloadSize)
            currentFrameBytes += payloadSize
        }
    }

    /** Emits the frame currently being assembled, if any. Called on disconnect and on stop. */
    fun flush() {
        synchronized(this) {
            flushLocked()
        }
    }

    private fun flushLocked() {
        if (buffer.size() <= 0) {
            droppingCurrentFrame = false
            return
        }
        val frame = buffer.toByteArray()
        buffer.reset()
        currentFrameBytes = 0
        droppingCurrentFrame = false
        if (frame.isEmpty()) return
        framesCompleted++
        onFrame(frame)
    }

    /** Small indirection so the byte layout is documented in one place. */
    private object OmiProtocolHeader {
        const val HEADER_BYTES = 3
    }
}
