package com.omilite.app.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object AppPermissions {

    /** Permissions required to scan/connect to the pendant (Android 12+ split them into nearby devices). */
    fun blePermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun notificationPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }

    fun allPermissions(): List<String> = blePermissions() + notificationPermissions()

    fun missing(context: Context): List<String> = allPermissions().filter { !isGranted(context, it) }

    fun hasBlePermissions(context: Context): Boolean = blePermissions().all { isGranted(context, it) }

    fun hasNotificationPermission(context: Context): Boolean = notificationPermissions().all { isGranted(context, it) }

    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
