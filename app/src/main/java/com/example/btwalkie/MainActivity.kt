package com.example.btwalkie

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnHost: Button
    private lateinit var btnDisconnect: Button
    private lateinit var lvPairedDevices: ListView
    private lateinit var btnTalk: Button

    private var bluetoothAdapter: BluetoothAdapter? = null
    private val pairedDevicesList = mutableListOf<BluetoothDevice>()

    private var acceptThread: AcceptThread? = null
    private var connectThread: ConnectThread? = null
    private var connectedThread: ConnectedThread? = null

    @Volatile
    private var isTalking = false
    private var talkThread: Thread? = null

    companion object {
        private const val APP_NAME = "BTWalkie"
        private val MY_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val REQUEST_PERMISSIONS = 100
        private const val SAMPLE_RATE = 16000
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnHost = findViewById(R.id.btnHost)
        btnDisconnect = findViewById(R.id.btnDisconnect)
        lvPairedDevices = findViewById(R.id.lvPairedDevices)
        btnTalk = findViewById(R.id.btnTalk)

        setTalkButtonColor("#424242")

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter

        if (bluetoothAdapter == null) {
            Toast.makeText(this, "هذا الجهاز لا يدعم البلوتوث", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setupButtons()
        checkAndRequestPermissions()
    }

    private fun setTalkButtonColor(hexColor: String) {
        val shape = GradientDrawable()
        shape.shape = GradientDrawable.OVAL
        shape.setColor(Color.parseColor(hexColor))
        btnTalk.background = shape
    }

    private fun hasAllPermissions(): Boolean {
        val required = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            required.add(Manifest.permission.BLUETOOTH_CONNECT)
            required.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        return required.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun checkAndRequestPermissions() {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQUEST_PERMISSIONS)
        } else {
            loadPairedDevices()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) {
            if (hasAllPermissions()) {
                loadPairedDevices()
            } else {
                Toast.makeText(this, "يجب منح صلاحيات البلوتوث والميكروفون ليعمل التطبيق", Toast.LENGTH_LONG).show()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedDevices() {
        if (!hasAllPermissions()) return
        if (bluetoothAdapter?.isEnabled != true) {
            updateStatus("يرجى تشغيل البلوتوث في الهاتف", "#FFA000")
            return
        }

        pairedDevicesList.clear()
        val bonded = bluetoothAdapter?.bondedDevices
        val displayNames = mutableListOf<String>()

        bonded?.forEach { device ->
            pairedDevicesList.add(device)
            val name = device.name ?: "جهاز غير معروف"
            displayNames.add("$name\n${device.address}")
        }

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, displayNames) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent) as TextView
                view.setTextColor(Color.WHITE)
                view.textSize = 15f
                view.setPadding(24, 24, 24, 24)
                return view
            }
        }
        lvPairedDevices.adapter = adapter
    }

    @SuppressLint("MissingPermission", "ClickableViewAccessibility")
    private fun setupButtons() {
        btnHost.setOnClickListener {
            if (!hasAllPermissions()) {
                checkAndRequestPermissions()
                return@setOnClickListener
            }
            if (bluetoothAdapter?.isEnabled != true) {
                Toast.makeText(this, "شغّل البلوتوث أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startHosting()
        }

        btnDisconnect.setOnClickListener {
            disconnectAll()
        }

        lvPairedDevices.setOnItemClickListener { _, _, position, _ ->
            if (!hasAllPermissions()) {
                checkAndRequestPermissions()
                return@setOnItemClickListener
            }
            val device = pairedDevicesList[position]
            connectToDevice(device)
        }

        btnTalk.setOnTouchListener { _, event ->
            if (!btnTalk.isEnabled) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startTalking()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopTalking()
                    true
                }
                else -> false
            }
        }
    }

    private fun startHosting() {
        disconnectAll(keepStatus = true)
        updateStatus("بانتظار اتصال الجهاز الآخر (مضيف)...", "#42A5F5")
        btnHost.isEnabled = false
        btnDisconnect.isEnabled = true

        acceptThread = AcceptThread()
        acceptThread?.start()
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        disconnectAll(keepStatus = true)
        val name = device.name ?: device.address
        updateStatus("جاري الاتصال بـ $name...", "#FFA000")
        btnHost.isEnabled = false
        btnDisconnect.isEnabled = true

        connectThread = ConnectThread(device)
        connectThread?.start()
    }

    private fun manageConnectedSocket(socket: BluetoothSocket, deviceName: String) {
        runOnUiThread {
            updateStatus("متصل بـ: $deviceName", "#66BB6A")
            btnHost.isEnabled = false
            btnDisconnect.isEnabled = true
            btnTalk.isEnabled = true
            setTalkButtonColor("#2E7D32")
        }

        connectedThread = ConnectedThread(socket)
        connectedThread?.start()
    }

    private fun disconnectAll(keepStatus: Boolean = false) {
        stopTalking()

        acceptThread?.cancel()
        acceptThread = null

        connectThread?.cancel()
        connectThread = null

        connectedThread?.cancel()
        connectedThread = null

        runOnUiThread {
            if (!keepStatus) {
                updateStatus("غير متصل", "#FFA000")
            }
            btnHost.isEnabled = true
            btnDisconnect.isEnabled = false
            btnTalk.isEnabled = false
            setTalkButtonColor("#424242")
        }
    }

    private fun updateStatus(text: String, colorHex: String) {
        runOnUiThread {
            tvStatus.text = text
            tvStatus.setTextColor(Color.parseColor(colorHex))
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTalking() {
        if (isTalking || connectedThread == null) return
        isTalking = true
        setTalkButtonColor("#E65100")
        btnTalk.text = "جاري التحدث..."

        talkThread = Thread {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            var audioRecord: AudioRecord? = null
            try {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )

                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    runOnUiThread {
                        Toast.makeText(this, "تعذر تشغيل الميكروفون", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }

                val buffer = ByteArray(1024)
                audioRecord.startRecording()

                while (isTalking && connectedThread != null) {
                    val readBytes = audioRecord.read(buffer, 0, buffer.size)
                    if (readBytes > 0) {
                        connectedThread?.write(buffer, readBytes)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try {
                    audioRecord?.stop()
                    audioRecord?.release()
                } catch (_: Exception) {
                }
            }
        }
        talkThread?.start()
    }

    private fun stopTalking() {
        isTalking = false
        talkThread = null
        runOnUiThread {
            if (btnTalk.isEnabled) {
                setTalkButtonColor("#2E7D32")
            }
            btnTalk.text = "اضغط مطولاً\nللتحدث"
        }
    }

    @SuppressLint("MissingPermission")
    private inner class AcceptThread : Thread() {
        private val serverSocket: BluetoothServerSocket? by lazy(LazyThreadSafetyMode.NONE) {
            bluetoothAdapter?.listenUsingRfcommWithServiceRecord(APP_NAME, MY_UUID)
        }

        override fun run() {
            var shouldLoop = true
            while (shouldLoop) {
                val socket: BluetoothSocket? = try {
                    serverSocket?.accept()
                } catch (e: IOException) {
                    shouldLoop = false
                    null
                }

                socket?.also {
                    val remoteName = it.remoteDevice?.name ?: "الجهاز المتصل"
                    try {
                        serverSocket?.close()
                    } catch (_: IOException) {
                    }
                    shouldLoop = false
                    manageConnectedSocket(it, remoteName)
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

    @SuppressLint("MissingPermission")
    private inner class ConnectThread(private val device: BluetoothDevice) : Thread() {
        private val socket: BluetoothSocket? by lazy(LazyThreadSafetyMode.NONE) {
            device.createRfcommSocketToServiceRecord(MY_UUID)
        }

        override fun run() {
            bluetoothAdapter?.cancelDiscovery()

            try {
                socket?.connect()
                val remoteName = device.name ?: device.address
                socket?.let { manageConnectedSocket(it, remoteName) }
            } catch (e: IOException) {
                cancel()
                runOnUiThread {
                    updateStatus("فشل الاتصال — تأكد أن الطرف الآخر فتح (مضيف)", "#EF5350")
                    btnHost.isEnabled = true
                    btnDisconnect.isEnabled = false
                }
            }
        }

        fun cancel() {
            try {
                socket?.close()
            } catch (_: IOException) {
            }
        }
    }

    private inner class ConnectedThread(private val socket: BluetoothSocket) : Thread() {
        private val inputStream: InputStream = socket.inputStream
        private val outputStream: OutputStream = socket.outputStream

        @Volatile
        private var isRunning = true

        override fun run() {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            var audioTrack: AudioTrack? = null
            try {
                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (audioTrack.state == AudioTrack.STATE_INITIALIZED) {
                    audioTrack.play()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            val buffer = ByteArray(1024)
            while (isRunning) {
                try {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead > 0) {
                        audioTrack?.write(buffer, 0, bytesRead)
                    } else if (bytesRead == -1) {
                        break
                    }
                } catch (e: IOException) {
                    break
                }
            }

            try {
                audioTrack?.stop()
                audioTrack?.release()
            } catch (_: Exception) {
            }

            if (isRunning) {
                disconnectAll()
            }
        }

        fun write(bytes: ByteArray, length: Int) {
            try {
                outputStream.write(bytes, 0, length)
                outputStream.flush()
            } catch (e: IOException) {
                disconnectAll()
            }
        }

        fun cancel() {
            isRunning = false
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        disconnectAll()
    }
}
