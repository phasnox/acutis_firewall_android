package com.acutis.firewall.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Safety outcome for one package's suspension state.
 *
 * [MISSING] is reported only when the platform confirms the package is not
 * installed; ownership and other platform failures stay [UNKNOWN].
 */
enum class SuspensionState {
    SUSPENDED,
    ACTIVE,
    MISSING,
    UNKNOWN
}

/**
 * Policy wrapper for scheduled app suspension.
 *
 * Like [UninstallProtectionManager], every [DevicePolicyManager] call here is
 * wrapped so a missing device owner or an OEM/platform refusal degrades to a
 * reported failure instead of crashing the app.
 */
@Singleton
class AppBlockPolicyManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val devicePolicyManager: DevicePolicyManager,
    private val uninstallProtection: UninstallProtectionManager
) {

    private val componentName
        get() = uninstallProtection.componentName

    /**
     * Mirrors [UninstallProtectionManager.isDeviceOwner], reporting false when
     * the platform check itself fails.
     */
    fun isAvailable(): Boolean = uninstallProtection.isDeviceOwner()

    /** Current device-owner probe, or null when the platform call failed. */
    fun ownerStatus(): Boolean? = uninstallProtection.ownerStatus()

    /**
     * Queries the platform for [packageName]'s suspension state. Non-owners get
     * [SuspensionState.UNKNOWN] without issuing a state request, since the
     * platform would reject it. Only a verified
     * [PackageManager.NameNotFoundException] means the package is missing; other
     * platform failures are reported as [SuspensionState.UNKNOWN].
     */
    fun suspensionState(packageName: String): SuspensionState {
        if (ownerStatus() != true) return SuspensionState.UNKNOWN

        return try {
            if (devicePolicyManager.isPackageSuspended(componentName, packageName)) {
                SuspensionState.SUSPENDED
            } else {
                SuspensionState.ACTIVE
            }
        } catch (e: PackageManager.NameNotFoundException) {
            SuspensionState.MISSING
        } catch (e: RuntimeException) {
            Log.w(TAG, "isPackageSuspended failed for $packageName", e)
            SuspensionState.UNKNOWN
        }
    }

    /**
     * Suspends or unsuspends [packages] in one platform batch and returns the
     * package names whose state was not applied.
     *
     * Empty requests and this app's own package are never sent to the platform;
     * this app is refused and reported as failed. When device ownership is
     * unavailable or the platform refuses/throws, every requested package is
     * reported as failed so callers never mistake a refusal for success.
     */
    fun setSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        if (packages.isEmpty()) return emptySet()

        val selfPackage = context.packageName
        val refused = if (selfPackage in packages) setOf(selfPackage) else emptySet()
        val targets = packages - selfPackage
        if (targets.isEmpty()) return refused
        if (ownerStatus() != true) return refused + targets

        val platformFailures: Array<out String>? = try {
            devicePolicyManager.setPackagesSuspended(
                componentName,
                targets.toTypedArray(),
                suspended
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "setPackagesSuspended failed for $targets", e)
            return refused + targets
        }
        return refused + (platformFailures?.toSet() ?: targets)
    }

    private companion object {
        const val TAG = "AppBlockPolicy"
    }
}
