package com.boxvpn.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.NetworkInterface
import java.util.concurrent.Executors

/**
 * VPN service hosting the sing-box core (libbox).
 * NOTE: the PlatformInterface block below matches sing-box v1.10.x.
 * If you bump SING_BOX_VERSION in the workflow, adjust this block accordingly.
 */
class VpnCoreService : VpnService(), PlatformInterface {

    companion object {
        const val ACTION_START = "com.boxvpn.app.START"
        const val ACTION_STOP = "com.boxvpn.app.STOP"
        const val ACTION_STATE = "com.boxvpn.app.STATE"

        /** 0 = stopped, 1 = starting, 2 = running */
        @Volatile var state = 0
        @Volatile var error: String? = null
        private var libReady = false
        private const val TAG = "BoxVPN"
    }

    private var box: BoxService? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private val worker = Executors.newSingleThreadExecutor()

    // ---------------------------------------------------------------- lifecycle

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> worker.execute { stopCore() }
            ACTION_START -> {
                startForegroundNow()
                worker.execute { startCore() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        worker.execute { stopCore() }
    }

    override fun onDestroy() {
        worker.execute { closeBox() }
        super.onDestroy()
    }

    private fun startCore() {
        if (state != 0) return
        setState(1, null)
        try {
            val store = ConfigStore(this)
            val profile = store.selectedProfile() ?: throw IllegalStateException("No server selected")
            val config = ConfigBuilder.build(
                LinkParser.toOutbound(profile.link), store.hotspot, store.hotspotPort
            )
            if (!libReady) {
                val base = filesDir.absolutePath
                Libbox.setup(base, base, cacheDir.absolutePath, false)
                libReady = true
            }
            val svc = Libbox.newService(config, this)
            svc.start()
            box = svc
            setState(2, null)
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            closeBox()
            setState(0, t.message ?: t.javaClass.simpleName)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopCore() {
        closeBox()
        setState(0, null)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeBox() {
        try { box?.close() } catch (_: Throwable) {}
        box = null
        netCb?.let {
            try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (_: Throwable) {}
        }
        netCb = null
    }

    private fun setState(s: Int, err: String?) {
        state = s
        error = err
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("vpn", "VPN", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, VpnCoreService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, "vpn")
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_running))
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, 1, n, type)
    }

    // ---------------------------------------------------------------- PlatformInterface (sing-box 1.10.x)

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) throw IllegalStateException("VPN permission missing")
        val b = Builder().setSession(getString(R.string.app_name)).setMtu(options.getMTU())
        var hasV6 = false
        val v4 = options.getInet4Address()
        while (v4.hasNext()) { val a = v4.next(); b.addAddress(a.address(), a.prefix()) }
        val v6 = options.getInet6Address()
        while (v6.hasNext()) { val a = v6.next(); b.addAddress(a.address(), a.prefix()); hasV6 = true }
        if (options.getAutoRoute()) {
            b.addDnsServer(options.getDNSServerAddress().getValue())
            b.addRoute("0.0.0.0", 0)
            if (hasV6) b.addRoute("::", 0)
        }
        val pfd = b.establish() ?: throw IllegalStateException("VPN establish() failed")
        return pfd.detachFd()
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun writeLog(message: String) {
        Log.d(TAG, message)
    }

    override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    override fun findConnectionOwner(
        ipProtocol: Int, sourceAddress: String, sourcePort: Int,
        destinationAddress: String, destinationPort: Int
    ): Int = throw UnsupportedOperationException()

    override fun packageNameByUid(uid: Int): String = throw UnsupportedOperationException()

    override fun uidByPackageName(packageName: String): Int = throw UnsupportedOperationException()

    override fun usePlatformDefaultInterfaceMonitor(): Boolean = true

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        val cm = getSystemService(ConnectivityManager::class.java)
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = push(cm, network, listener)
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = push(cm, network, listener)
            override fun onLost(network: Network) = listener.updateDefaultInterface("", -1)
        }
        netCb = cb
        cm.registerNetworkCallback(req, cb)
    }

    private fun push(cm: ConnectivityManager, n: Network, listener: InterfaceUpdateListener) {
        val name = cm.getLinkProperties(n)?.interfaceName ?: return
        val idx = try { NetworkInterface.getByName(name)?.index } catch (_: Exception) { null } ?: return
        listener.updateDefaultInterface(name, idx)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        netCb?.let {
            try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (_: Throwable) {}
        }
        netCb = null
    }

    override fun usePlatformInterfaceGetter(): Boolean = false

    override fun getInterfaces(): NetworkInterfaceIterator = throw UnsupportedOperationException()

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? = null

    override fun clearDNSCache() {}
}
