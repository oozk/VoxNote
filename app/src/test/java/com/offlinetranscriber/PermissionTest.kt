package com.offlinetranscriber

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Nothing can leave the phone, also when a library asks for it in its own manifest. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33], application = android.app.Application::class)
class PermissionTest {
    @Test fun noNetwork() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val all = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toList()
        assertTrue("$all", "android.permission.RECORD_AUDIO" in all)
        for (p in listOf("INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE", "BLUETOOTH_CONNECT", "NFC")) assertFalse(p, "android.permission.$p" in all)
    }
}
