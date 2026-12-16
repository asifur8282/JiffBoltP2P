package com.jiffboltp2p.client.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

class DiscoveryManager(
    private val context: Context,
    private val onPeerDiscovered: (name: String, ip: String, port: Int) -> Unit
) {

    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var isDiscovering = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeServiceCallbacks = mutableListOf<NsdManager.ServiceInfoCallback>()

    fun startDiscovery() {
        registerNetworkWatcher()
        startNsdInternal()
    }

    private fun registerNetworkWatcher() {
        if (networkCallback != null || connectivityManager == null) return
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.postDelayed({
                        Log.d("BoltP2PNSD", "Network changed/available; restarting NSD discovery")
                        stopNsdInternal()
                        startNsdInternal()
                    }, 800L)
                }

                override fun onLost(network: Network) {
                    mainHandler.post {
                        stopNsdInternal()
                    }
                }
            }
            connectivityManager.registerNetworkCallback(request, cb)
            networkCallback = cb
        } catch (e: Exception) {
            Log.w("BoltP2PNSD", "NetworkCallback registration failed: ${e.message}")
        }
    }

    private fun startNsdInternal() {
        if (isDiscovering || nsdManager == null) return

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                isDiscovering = true
                Log.d("BoltP2PNSD", "NSD discovery started: $regType")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                Log.d("BoltP2PNSD", "Service found: ${service.serviceName}")
                if (service.serviceType.contains("_jiffboltp2p._tcp") || service.serviceType.contains("_boltp2p._tcp")) {
                    resolveService(service)
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                Log.d("BoltP2PNSD", "Service lost: ${service.serviceName}")
            }

            override fun onDiscoveryStopped(serviceType: String) {
                isDiscovering = false
                Log.d("BoltP2PNSD", "Discovery stopped.")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                isDiscovering = false
                Log.e("BoltP2PNSD", "Start discovery failed: $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e("BoltP2PNSD", "Stop discovery failed: $errorCode")
            }
        }

        try {
            nsdManager.discoverServices("_jiffboltp2p._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) {
            Log.e("BoltP2PNSD", "Failed to start NSD: ${e.message}")
        }
    }

    private fun resolveService(serviceInfo: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceUpdated(service: NsdServiceInfo) {
                    val host = service.hostAddresses
                        .mapNotNull { it.hostAddress }
                        .firstOrNull { !it.startsWith("127.") && !it.startsWith("169.254.") && !it.contains(":") }
                        ?: return
                    onPeerDiscovered(service.serviceName, host, service.port)
                }
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
            }
            activeServiceCallbacks.add(cb)
            try {
                nsdManager?.registerServiceInfoCallback(
                    serviceInfo,
                    androidx.core.content.ContextCompat.getMainExecutor(context),
                    cb
                )
            } catch (e: Exception) {
                Log.w("BoltP2PNSD", "registerServiceInfoCallback failed: ${e.message}")
            }
        } else {
            @Suppress("DEPRECATION")
            nsdManager?.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w("BoltP2PNSD", "Resolve failed: $errorCode")
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = serviceInfo.host?.hostAddress ?: return
                    if (!host.startsWith("127.") && !host.startsWith("169.254.")) {
                        onPeerDiscovered(serviceInfo.serviceName, host, serviceInfo.port)
                    }
                }
            })
        }
    }

    private fun stopNsdInternal() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && nsdManager != null) {
            for (cb in activeServiceCallbacks) {
                try {
                    nsdManager.unregisterServiceInfoCallback(cb)
                } catch (_: Exception) {}
            }
            activeServiceCallbacks.clear()
        }
        if (isDiscovering && nsdManager != null && discoveryListener != null) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener)
            } catch (_: Exception) {}
            isDiscovering = false
            discoveryListener = null
        }
    }

    fun stopDiscovery() {
        stopNsdInternal()
        if (networkCallback != null && connectivityManager != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback!!)
            } catch (_: Exception) {}
            networkCallback = null
        }
    }
}
