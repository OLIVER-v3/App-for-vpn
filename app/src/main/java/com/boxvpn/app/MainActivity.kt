package com.boxvpn.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.boxvpn.app.databinding.ActivityMainBinding
import com.google.android.material.color.MaterialColors
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var store: ConfigStore
    private lateinit var adapter: ArrayAdapter<String>

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            if (r.resultCode == RESULT_OK) launchService() else toast(R.string.perm_denied)
        }
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { askVpn() }
    private val scan = registerForActivityResult(ScanContract()) { r ->
        r.contents?.let { importText(it) }
    }
    private val pickFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { importUri(it) }
        }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        store = ConfigStore(this)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, mutableListOf<String>())
        b.list.adapter = adapter
        b.list.setOnItemClickListener { _, _, pos, _ -> store.selected = pos }
        b.list.setOnItemLongClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this)
                .setMessage(R.string.delete_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ -> store.remove(pos); refreshList() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        b.btnPower.setOnClickListener { onPower() }

        b.swHotspot.isChecked = store.hotspot
        b.swHotspot.setOnCheckedChangeListener { _, checked ->
            store.hotspot = checked
            updateHotspotInfo()
            if (VpnCoreService.state != 0) toast(R.string.hotspot_restart)
        }

        b.btnPaste.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            if (text.isNullOrBlank()) toast(R.string.no_links) else importText(text)
        }
        b.btnScan.setOnClickListener {
            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false))
        }
        b.btnFile.setOnClickListener { pickFile.launch(arrayOf("*/*")) }

        refreshList()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this, receiver, IntentFilter(VpnCoreService.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        render()
        updateHotspotInfo()
    }

    override fun onStop() {
        unregisterReceiver(receiver)
        super.onStop()
    }

    // ------------------------------------------------------------ power button

    private fun onPower() {
        if (VpnCoreService.state == 0) start()
        else startService(Intent(this, VpnCoreService::class.java).setAction(VpnCoreService.ACTION_STOP))
    }

    private fun start() {
        if (store.selectedProfile() == null) { toast(R.string.no_server); return }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else askVpn()
    }

    private fun askVpn() {
        val i = VpnService.prepare(this)
        if (i != null) vpnPermission.launch(i) else launchService()
    }

    private fun launchService() {
        ContextCompat.startForegroundService(
            this, Intent(this, VpnCoreService::class.java).setAction(VpnCoreService.ACTION_START)
        )
    }

    private fun render() {
        val s = VpnCoreService.state
        b.btnPower.text = getString(if (s == 0) R.string.start else R.string.stop)
        b.btnPower.setBackgroundResource(if (s == 2) R.drawable.bg_power_on else R.drawable.bg_power_off)
        b.btnPower.setTextColor(
            if (s == 2) Color.WHITE
            else MaterialColors.getColor(b.btnPower, com.google.android.material.R.attr.colorOnSurface)
        )
        b.status.text = when (s) {
            1 -> getString(R.string.connecting)
            2 -> getString(R.string.connected)
            else -> VpnCoreService.error?.let { "⚠ $it" } ?: getString(R.string.disconnected)
        }
    }

    // ------------------------------------------------------------ import

    private fun handleIntent(i: Intent?) {
        i ?: return
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { uri ->
                if (uri.scheme == "content" || uri.scheme == "file") importUri(uri)
                else importText(uri.toString())
            }
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { importText(it) }
        }
        setIntent(Intent())
    }

    private fun importUri(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            if (text.length > 5_000_000) { toast(R.string.no_links); return }
            importText(text)
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "error", Toast.LENGTH_LONG).show()
        }
    }

    private fun importText(text: String) {
        val links = LinkParser.extractLinks(text)
        if (links.isEmpty()) { toast(R.string.no_links); return }
        val n = store.add(links)
        refreshList()
        Toast.makeText(this, getString(R.string.imported, n), Toast.LENGTH_SHORT).show()
    }

    private fun refreshList() {
        val ps = store.profiles()
        adapter.clear()
        adapter.addAll(ps.map { "${it.name}   ·   ${LinkParser.protocol(it.link).uppercase()}" })
        adapter.notifyDataSetChanged()
        if (ps.isNotEmpty()) b.list.setItemChecked(store.selected.coerceIn(0, ps.size - 1), true)
    }

    // ------------------------------------------------------------ hotspot info

    private fun updateHotspotInfo() {
        if (!store.hotspot) { b.hotspotInfo.text = getString(R.string.hotspot_hint); return }
        val ips = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        } catch (_: Exception) { emptyList() }
        val port = store.hotspotPort
        b.hotspotInfo.text = getString(R.string.hotspot_on) + "\n" +
            (if (ips.isEmpty()) "0.0.0.0:$port" else ips.joinToString("\n") { "$it:$port" })
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
}
