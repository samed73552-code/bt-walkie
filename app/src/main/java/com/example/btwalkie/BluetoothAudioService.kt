package com.example.btwalkie

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("MissingPermission")
class BluetoothAudioService(
    private val bluetoothAdapter: BluetoothAdapter,
    private val listener: Listener
) {
    interface Listener {
        fun onListening()
        fun onConnecting()
        fun onConnected(deviceName: String)
        fun onDisconnected(reason: String?)
        fun onReceivingAudio(isReceiving: Boolean)
    }

    companion object {
        private const val APP_NAME = "BTWalkieTalkie"
        private val SERVICE_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")

        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
        private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val FRAME_SIZE = 1024
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var acceptThread: AcceptThread? = null
    private var connectThread: ConnectThread? = null
    private var connectedThread: ConnectedThread? = null

    private val isTransmitting = AtomicBoolean(false)

    @Synchronized
    fun startServer() {
        stopAllConnections()
        acceptThread = AcceptThread().apply { start() }
        mainHandler.post { listener.onListening() }
    }

    @Synchronized
    fun connectToDevice(device: BluetoothDevice) {
        stopAllConnections()
        connectThread = ConnectThread(device).apply { start() }
        mainHandler.post { listener.onConnecting() }
    }

    @Synchronized
    fun stopAllConnections() {
        isTransmitting.set(false)
        acceptThread?.cancel()
        acceptThread = null
        connectThread?.cancel()
        connectThread = null
        connectedThread?.cancel()
        connectedThread = null
    }

    fun startTalking() {
        if (connectedThread != null) {
            isTransmitting.set(true)
        }
    }

    fun stopTalking() {
        isTransmitting.set(false)
    }

    @Synchronized
    private fun manageConnectedSocket(socket: BluetoothSocket, device: BluetoothDevice) {
        acceptThread?.cancel()
        acceptThread = null
        connectThread = null
        connectedThread?.cancel()

        connectedThread = ConnectedThread(socket).apply { start() }
        val name = device.name ?: device.address
        mainHandler.post { listener.onConnected(name) }
    }

    private inner class AcceptThread : Thread() {
        private val serverSocket: BluetoothServerSocket? by lazy {
            try {
                bluetoothAdapter.listenUsingRfcommWithServiceRecord(APP_NAME, SERVICE_UUID)
            } catch (e: IOException) {
                null
            }
        }

        override fun run() {
            var socket: BluetoothSocket?
            while (!isInterrupted) {
                socket = try {
                    serverSocket?.accept()
                } catch (e: IOException) {
                    break
                }
                if (socket != null) {
                    manageConnectedSocket(socket, socket.remoteDevice)
                    cancel()
                    break
                }
            }
        }

        fun cancel() {
            try {
                serverSocket?.close()
            } catch (_: IOException) {
            }
        }
    }

    private inner class ConnectThread(private val device: BluetoothDevice) : Thread() {
        private var socket: BluetoothSocket? = try {
            device.createRfcommSocketToServiceRecord(SERVICE_UUID)
        } catch (e: IOException) {
            null
        }
        @Volatile
        private var handoffComplete = false

        override fun run() {
            bluetoothAdapter.cancelDiscovery()
            val mmSocket = socket ?: run {
                mainHandler.post { listener.onDisconnected("تعذر إنشاء قناة الاتصال") }
                return
            }

            try {
                mmSocket.connect()
                handoffComplete = true
                manageConnectedSocket(mmSocket, device)
            } catch (e: IOException) {
                try {
                    mmSocket.close()
                } catch (_: IOException) {
                }
                mainHandler.post { listener.onDisconnected("فشل الاتصال بالجهاز") }
            }
        }

        fun cancel() {
            if (!handoffComplete) {
                try {
                    socket?.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private inner class ConnectedThread(private val socket: BluetoothSocket) : Thread() {
        private val inputStream: InputStream = socket.inputStream
        private val outputStream: OutputStream = socket.outputStream
        private val running = AtomicBoolean(true)
        private var txThread: Thread? = null

        override fun run() {
            txThread = Thread { runAudioTransmitLoop() }.apply { start() }
            runAudioReceiveLoop()
        }

        private fun runAudioTransmitLoop() {
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, AUDIO_FORMAT)
            val bufferSize = maxOf(minBuffer, FRAME_SIZE * 2)
            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_IN,
                AUDIO_FORMAT,
                bufferSize
            )

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                return
            }

            val buffer = ByteArray(FRAME_SIZE)
            audioRecord.startRecording()

            try {
                while (running.get()) {
                    if (isTransmitting.get()) {
                        val read = audioRecord.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            outputStream.write(buffer, 0, read)
                        }
                    } else {
                        sleep(20)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    audioRecord.stop()
                    audioRecord.release()
                } catch (_: Exception) {
                }
            }
        }

        private fun runAudioReceiveLoop() {
            val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, AUDIO_FORMAT)
            val bufferSize = maxOf(minBuffer, FRAME_SIZE * 2)

            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AUDIO_FORMAT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNEL_OUT)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            audioTrack.play()
            val buffer = ByteArray(FRAME_SIZE)

            try {
                while (running.get()) {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead > 0) {
                        mainHandler.post { listener.onReceivingAudio(true) }
                        audioTrack.write(buffer, 0, bytesRead)
                    } else if (bytesRead == -1) {
                        break
                    }
                }
            } catch (_: IOException) {
            } finally {
                running.set(false)
                try {
                    audioTrack.stop()
                    audioTrack.release()
                } catch (_: Exception) {
                }
                mainHandler.post {
                    listener.onReceivingAudio(false)
                    listener.onDisconnected("انقطع الاتصال")
                }
            }
        }

        fun cancel() {
            running.set(false)
            isTransmitting.set(false)
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }
}
