package com.example.btwalkie

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity(), BluetoothAudioService.Listener {

    private lateinit var tvStatus: TextView
    private lateinit var btnHost: MaterialButton
    private lateinit var btnDisconnect: MaterialButton
    private lateinit var btnPtt: MaterialButton
    private lateinit var lvDevices: ListView

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var audioService: BluetoothAudioService? = null
    private val pairedDevicesList = mutableListOf<BluetoothDevice>()
    private lateinit var devicesAdapter: ArrayAdapter<String>

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        if (allGranted) {
            setupBluetooth()
        } else {
            Toast.makeText(this, "يجب منح أذونات البلوتوث والميكروفون ليعمل التطبيق", Toast.LENGTH_LONG).show()
        }
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (bluetoothAdapter?.isEnabled == true) {
            loadPairedDevices()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnHost = findViewById(R.id.btnHost)
        btnDisconnect = findViewById(R.id.btnDisconnect)
        btnPtt = findViewById(R.id.btnPtt)
        lvDevices = findViewById(R.id.lvDevices)

        devicesAdapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_1,
            mutableListOf()
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                (view as? TextView)?.setTextColor(0xFFFFFFFF.toInt())
                return view
            }
        }
        lvDevices.adapter = devicesAdapter

        val btManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = btManager.adapter

        if (bluetoothAdapter == null) {
            Toast.makeText(this, "هذا الجهاز لا يدعم البلوتوث", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setupListeners()
        checkAndRequestPermissions()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupListeners() {
        btnHost.setOnClickListener {
            if (ensureBluetoothReady()) {
                audioService?.startServer()
            }
        }

        btnDisconnect.setOnClickListener {
            audioService?.stopAllConnections()
            updateDisconnectedUi("تم قطع الاتصال")
        }

        lvDevices.setOnItemClickListener { _, _, position, _ ->
            if (ensureBluetoothReady() && position in pairedDevicesList.indices) {
                val device = pairedDevicesList[position]
                audioService?.connectToDevice(device)
            }
        }

        btnPtt.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    audioService?.startTalking()
                    btnPtt.text = getString(R.string.ptt_talking)
                    btnPtt.setBackgroundColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    audioService?.stopTalking()
                    btnPtt.text = getString(R.string.ptt_idle)
                    btnPtt.setBackgroundColor(0xFF2E7D32.toInt())
                    true
                }
                else -> false
            }
        }
    }

    private fun checkAndRequestPermissions() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            needed.add(Manifest.permission.BLUETOOTH_SCAN)
            needed.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            needed.add(Manifest.permission.BLUETOOTH)
            needed.add(Manifest.permission.BLUETOOTH_ADMIN)
        }

        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            setupBluetooth()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun setupBluetooth() {
        val adapter = bluetoothAdapter ?: return
        audioService = BluetoothAudioService(adapter, this)
        if (!adapter.isEnabled) {
            val enableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            enableBtLauncher.launch(enableIntent)
        } else {
            loadPairedDevices()
        }
    }

    private fun ensureBluetoothReady(): Boolean {
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled) {
            val enableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            enableBtLauncher.launch(enableIntent)
            return false
        }
        if (audioService == null) {
            audioService = BluetoothAudioService(adapter, this)
        }
        loadPairedDevices()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedDevices() {
        pairedDevicesList.clear()
        devicesAdapter.clear()
        val bonded = bluetoothAdapter?.bondedDevices ?: emptySet()
        for (device in bonded) {
            pairedDevicesList.add(device)
            devicesAdapter.add("${device.name ?: "جهاز غير معروف"}\n${device.address}")
        }
        devicesAdapter.notifyDataSetChanged()
    }

    override fun onListening() {
        tvStatus.text = getString(R.string.status_listening)
        btnHost.isEnabled = false
        btnDisconnect.isEnabled = true
        btnPtt.isEnabled = false
    }

    override fun onConnecting() {
        tvStatus.text = getString(R.string.status_connecting)
        btnHost.isEnabled = false
        btnDisconnect.isEnabled = true
        btnPtt.isEnabled = false
    }

    override fun onConnected(deviceName: String) {
        tvStatus.text = getString(R.string.status_connected, deviceName)
        btnHost.isEnabled = false
        btnDisconnect.isEnabled = true
        btnPtt.isEnabled = true
    }

    override fun onDisconnected(reason: String?) {
        updateDisconnectedUi(reason)
    }

    override fun onReceivingAudio(isReceiving: Boolean) {
        if (isReceiving && btnPtt.isEnabled) {
            tvStatus.text = getString(R.string.ptt_receiving)
        }
    }

    private fun updateDisconnectedUi(reason: String?) {
        tvStatus.text = reason ?: getString(R.string.status_disconnected)
        btnHost.isEnabled = true
        btnDisconnect.isEnabled = false
        btnPtt.isEnabled = false
        btnPtt.text = getString(R.string.ptt_idle)
    }

    override fun onDestroy() {
        super.onDestroy()
        audioService?.stopAllConnections()
    }
}
