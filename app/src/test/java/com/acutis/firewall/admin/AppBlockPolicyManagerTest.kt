package com.acutis.firewall.admin

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Before
import org.junit.Test

class AppBlockPolicyManagerTest {

    private lateinit var context: Context
    private lateinit var dpm: DevicePolicyManager
    private lateinit var uninstallProtection: UninstallProtectionManager
    private lateinit var componentName: ComponentName
    private lateinit var manager: AppBlockPolicyManager

    @Before
    fun setup() {
        context = mockk(relaxed = true)
        every { context.packageName } returns SELF_PACKAGE
        dpm = mockk(relaxed = true)
        componentName = mockk(relaxed = true)
        uninstallProtection = mockk(relaxed = true)
        every { uninstallProtection.componentName } returns componentName
        manager = AppBlockPolicyManager(context, dpm, uninstallProtection)
    }

    @Test
    fun `isAvailable mirrors isDeviceOwner`() {
        every { uninstallProtection.isDeviceOwner() } returns true
        assertThat(manager.isAvailable()).isTrue()

        every { uninstallProtection.isDeviceOwner() } returns false
        assertThat(manager.isAvailable()).isFalse()
    }

    @Test
    fun `ownerStatus delegates the nullable owner probe`() {
        every { uninstallProtection.ownerStatus() } returns null
        assertThat(manager.ownerStatus()).isNull()

        every { uninstallProtection.ownerStatus() } returns true
        assertThat(manager.ownerStatus()).isEqualTo(true)

        every { uninstallProtection.ownerStatus() } returns false
        assertThat(manager.ownerStatus()).isEqualTo(false)
    }

    @Test
    fun `suspensionState returns verified suspended and active states`() {
        every { uninstallProtection.ownerStatus() } returns true
        every { dpm.isPackageSuspended(componentName, "com.example.paused") } returns true
        every { dpm.isPackageSuspended(componentName, "com.example.active") } returns false

        assertThat(manager.suspensionState("com.example.paused"))
            .isEqualTo(SuspensionState.SUSPENDED)
        assertThat(manager.suspensionState("com.example.active"))
            .isEqualTo(SuspensionState.ACTIVE)
    }

    @Test
    fun `suspensionState reports missing only for NameNotFoundException`() {
        every { uninstallProtection.ownerStatus() } returns true
        every {
            dpm.isPackageSuspended(componentName, "com.example.missing")
        } throws PackageManager.NameNotFoundException("gone")

        assertThat(manager.suspensionState("com.example.missing"))
            .isEqualTo(SuspensionState.MISSING)
    }

    @Test
    fun `suspensionState reports unknown for security illegal and other runtime errors`() {
        every { uninstallProtection.ownerStatus() } returns true
        every {
            dpm.isPackageSuspended(componentName, "com.example.security")
        } throws SecurityException("denied")
        every {
            dpm.isPackageSuspended(componentName, "com.example.illegal")
        } throws IllegalArgumentException("bad package")
        every {
            dpm.isPackageSuspended(componentName, "com.example.runtime")
        } throws RuntimeException("oem failure")

        assertThat(manager.suspensionState("com.example.security"))
            .isEqualTo(SuspensionState.UNKNOWN)
        assertThat(manager.suspensionState("com.example.illegal"))
            .isEqualTo(SuspensionState.UNKNOWN)
        assertThat(manager.suspensionState("com.example.runtime"))
            .isEqualTo(SuspensionState.UNKNOWN)
    }

    @Test
    fun `suspensionState skips platform state requests for nonowners and probe errors`() {
        every { uninstallProtection.ownerStatus() } returns false
        assertThat(manager.suspensionState("com.example.app"))
            .isEqualTo(SuspensionState.UNKNOWN)

        every { uninstallProtection.ownerStatus() } returns null
        assertThat(manager.suspensionState("com.example.app"))
            .isEqualTo(SuspensionState.UNKNOWN)

        verify(exactly = 0) { dpm.isPackageSuspended(any(), any()) }
    }

    @Test
    fun `setSuspended returns only platform failures for a batch`() {
        every { uninstallProtection.ownerStatus() } returns true
        every {
            dpm.setPackagesSuspended(
                componentName,
                match { it.toSet() == setOf("com.example.one", "com.example.two") },
                true
            )
        } returns arrayOf("com.example.two")

        val failures = manager.setSuspended(
            setOf("com.example.one", "com.example.two"),
            suspended = true
        )

        assertThat(failures).isEqualTo(setOf("com.example.two"))
        verify(exactly = 1) {
            dpm.setPackagesSuspended(
                componentName,
                match { it.toSet() == setOf("com.example.one", "com.example.two") },
                true
            )
        }
    }

    @Test
    fun `setSuspended reports every requested package failed on SecurityException`() {
        every { uninstallProtection.ownerStatus() } returns true
        every {
            dpm.setPackagesSuspended(componentName, any(), true)
        } throws SecurityException("denied")

        val failures = manager.setSuspended(
            setOf("com.example.one", "com.example.two"),
            suspended = true
        )

        assertThat(failures).isEqualTo(setOf("com.example.one", "com.example.two"))
    }

    @Test
    fun `setSuspended reports every requested package failed on IllegalArgumentException`() {
        every { uninstallProtection.ownerStatus() } returns true
        every {
            dpm.setPackagesSuspended(componentName, any(), false)
        } throws IllegalArgumentException("bad package")

        val failures = manager.setSuspended(
            setOf("com.example.one", "com.example.two"),
            suspended = false
        )

        assertThat(failures).isEqualTo(setOf("com.example.one", "com.example.two"))
    }

    @Test
    fun `setSuspended skips empty requests`() {
        assertThat(manager.setSuspended(emptySet(), suspended = true)).isEmpty()

        verify(exactly = 0) { dpm.setPackagesSuspended(any(), any(), any()) }
    }

    @Test
    fun `setSuspended refuses own package and reports it as failed`() {
        val onlySelfFailures = manager.setSuspended(setOf(SELF_PACKAGE), suspended = true)
        assertThat(onlySelfFailures).isEqualTo(setOf(SELF_PACKAGE))
        verify(exactly = 0) { dpm.setPackagesSuspended(any(), any(), any()) }

        every { uninstallProtection.ownerStatus() } returns true
        every {
            dpm.setPackagesSuspended(
                componentName,
                match { it.toSet() == setOf("com.example.other") },
                true
            )
        } returns emptyArray()

        val failures = manager.setSuspended(
            setOf(SELF_PACKAGE, "com.example.other"),
            suspended = true
        )

        assertThat(failures).isEqualTo(setOf(SELF_PACKAGE))
        verify(exactly = 1) {
            dpm.setPackagesSuspended(
                componentName,
                match { it.toSet() == setOf("com.example.other") },
                true
            )
        }
    }

    @Test
    fun `setSuspended reports all requested packages failed when ownership is unavailable`() {
        every { uninstallProtection.ownerStatus() } returns false
        assertThat(manager.setSuspended(setOf("com.example.one", "com.example.two"), true))
            .isEqualTo(setOf("com.example.one", "com.example.two"))

        every { uninstallProtection.ownerStatus() } returns null
        assertThat(manager.setSuspended(setOf("com.example.one"), false))
            .isEqualTo(setOf("com.example.one"))

        verify(exactly = 0) { dpm.setPackagesSuspended(any(), any(), any()) }
    }

    private companion object {
        const val SELF_PACKAGE = "com.acutis.firewall"
    }
}
