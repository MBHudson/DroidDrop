package com.droiddrop.app

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Resolves the phone's LAN IPv4 address so we can show the URL other devices
 * on the same network can use to reach the hosted folder.
 *
 * Strategy (in order):
 *  1. Enumerate network interfaces and pick the first site-local IPv4 address.
 *     This is the most robust on modern Android and needs no dangerous permission.
 *  2. If (1) fails and we hold ACCESS_WIFI_STATE, fall back to the Wi-Fi info
 *     reported by [WifiManager] (handy on some OEM builds).
 */
object LanInfo {

    private fun hasPermission(context: Context, permission: String): Boolean {
        return try {
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }
    }

    /** Best-effort LAN IPv4 address, or null if none can be determined. */
    fun getLanIpv4(context: Context): String? {
        getInterfaceAddress()?.let { return it }

        if (hasPermission(context, android.Manifest.permission.ACCESS_WIFI_STATE)) {
            getWifiAddress(context)?.let { return it }
        }
        return null
    }

    private fun getInterfaceAddress(): String? {
        val interfaces: List<NetworkInterface> = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (e: Exception) {
            emptyList()
        }
        for (networkInterface in interfaces) {
            if (!networkInterface.isUp || networkInterface.isLoopback) continue
            for (address in Collections.list(networkInterface.inetAddresses)) {
                if (address is Inet4Address &&
                    !address.isLoopbackAddress &&
                    address.isSiteLocalAddress) {
                    return address.hostAddress
                }
            }
        }
        return null
    }

    private fun getWifiAddress(context: Context): String? {
        return try {
            val manager = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val info = manager.connectionInfo ?: return null
            val ip = info.ipAddress.toLong()
            if (ip == 0L) return null
            StringBuilder().apply {
                append(ip and 0xFF).append('.')
                append((ip ushr 8) and 0xFF).append('.')
                append((ip ushr 16) and 0xFF).append('.')
                append(ip ushr 24 and 0xFF)
            }.toString()
        } catch (e: Exception) {
            null
        }
    }
}
