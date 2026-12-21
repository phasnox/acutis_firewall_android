package com.acutis.firewall

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Locks in manifest attributes that the v1.0.3 manual test report flagged.
 * Predictive back (OnBackInvokedCallback) requires the application-level
 * attribute to be set; if the attribute is dropped, this test fails before
 * the regression ships.
 */
class ManifestAttributesTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun manifest(): File {
        // Tests run with working dir = app module root.
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("AndroidManifest.xml not found. cwd=${File(".").absolutePath}")
    }

    @Test
    fun `application enables OnBackInvokedCallback`() {
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifest())

        val app = doc.getElementsByTagName("application").item(0)
            ?: error("No <application> element in AndroidManifest.xml")
        val attr = app.attributes.getNamedItemNS(androidNs, "enableOnBackInvokedCallback")
            ?: error("android:enableOnBackInvokedCallback attribute is missing")

        assertThat(attr.nodeValue).isEqualTo("true")
    }

    /**
     * Uninstall protection is silently load-bearing on these three attributes: drop
     * the permission and any app can spoof the admin broadcasts; drop the meta-data
     * or the exported flag and the component stops resolving as a device admin at
     * all, so protection just quietly stops working.
     */
    @Test
    fun `device admin receiver is declared correctly`() {
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifest())

        val receivers = doc.getElementsByTagName("receiver")
        var admin: org.w3c.dom.Node? = null
        for (i in 0 until receivers.length) {
            val node = receivers.item(i)
            val name = node.attributes.getNamedItemNS(androidNs, "name")?.nodeValue
            if (name == ".admin.UninstallProtectionAdminReceiver") {
                admin = node
                break
            }
        }
        val receiver = admin ?: error("No .admin.UninstallProtectionAdminReceiver in AndroidManifest.xml")

        assertThat(receiver.attributes.getNamedItemNS(androidNs, "permission")?.nodeValue)
            .isEqualTo("android.permission.BIND_DEVICE_ADMIN")
        assertThat(receiver.attributes.getNamedItemNS(androidNs, "exported")?.nodeValue)
            .isEqualTo("true")

        val children = receiver.childNodes
        var hasDeviceAdminMetaData = false
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeName == "meta-data" &&
                child.attributes.getNamedItemNS(androidNs, "name")?.nodeValue ==
                "android.app.device_admin"
            ) {
                hasDeviceAdminMetaData = true
            }
        }
        assertThat(hasDeviceAdminMetaData).isTrue()
    }

    /**
     * Scheduled app blocking relies on a non-exported receiver that reconciles on
     * alarms, boot, package replacement, clock changes and exact-alarm permission
     * changes. Losing the permission or any action filter would make windows start
     * or stop late; exporting the receiver would let other apps trigger DPM work.
     */
    @Test
    fun `app block receiver and exact alarm permission are declared`() {
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifest())

        val permissions = doc.getElementsByTagName("uses-permission")
        var hasExactAlarmPermission = false
        for (i in 0 until permissions.length) {
            val node = permissions.item(i)
            if (node.attributes.getNamedItemNS(androidNs, "name")?.nodeValue ==
                "android.permission.SCHEDULE_EXACT_ALARM"
            ) {
                hasExactAlarmPermission = true
            }
        }
        assertThat(hasExactAlarmPermission).isTrue()

        val receivers = doc.getElementsByTagName("receiver")
        var appBlock: org.w3c.dom.Node? = null
        for (i in 0 until receivers.length) {
            val node = receivers.item(i)
            val name = node.attributes.getNamedItemNS(androidNs, "name")?.nodeValue
            if (name == ".service.AppBlockReceiver") {
                appBlock = node
                break
            }
        }
        val receiver = appBlock ?: error("No .service.AppBlockReceiver in AndroidManifest.xml")

        assertThat(receiver.attributes.getNamedItemNS(androidNs, "exported")?.nodeValue)
            .isEqualTo("false")

        val actions = (receiver as org.w3c.dom.Element).getElementsByTagName("action")
        val actionNames = (0 until actions.length).map { index ->
            actions.item(index).attributes.getNamedItemNS(androidNs, "name")?.nodeValue
        }
        assertThat(actionNames).containsExactly(
            "com.acutis.firewall.action.APP_BLOCK_RECONCILE",
            "android.intent.action.BOOT_COMPLETED",
            "android.intent.action.MY_PACKAGE_REPLACED",
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        )
    }
}
