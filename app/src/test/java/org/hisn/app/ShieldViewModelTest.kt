package org.hisn.app

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.MonotonicClockSnapshot
import org.hisn.core.engine.cooldown.CooldownLockManager
import org.hisn.core.engine.cooldown.CooldownLockRecord
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.cooldown.CooldownLockStore
import org.hisn.core.engine.cooldown.CooldownProtectedAction
import org.hisn.core.engine.lockdown.LockdownWindowStore
import org.hisn.core.engine.lockdown.TimeOfDay
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.hisn.core.engine.tamper.TamperStateStore
import org.hisn.recovery.domain.RescueMode
import org.hisn.vision.shield.GrayscaleModeEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ShieldViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class InMemoryCooldownStore : CooldownLockStore {
        var record: CooldownLockRecord? = null
        override fun load(): CooldownLockRecord? = record
        override fun save(record: CooldownLockRecord) {
            this.record = record
        }
        override fun clear() {
            record = null
        }
    }

    private class FakePolicyController(
        var lastLockDebugging: Boolean? = null,
        var lastEnforceVpn: Boolean? = null,
        var applyResult: PolicyApplyResult = PolicyApplyResult.Applied(setOf("no_safe_boot")),
    ) : FortressPolicyController {
        override fun inspectStatus(context: Context) = FortressPolicyStatus(
            isFortressFlavor = true,
            isDeviceOwnerActive = true,
            isSafeBootDisallowed = true,
            isProfileIsolationEnforced = true,
            sdkInt = Build.VERSION.SDK_INT,
        )

        override fun applyPhase0SpikePolicies(context: Context) = applyResult

        override fun applyPhase1FortressPolicies(
            context: Context,
            lockDebugging: Boolean,
            enforceAlwaysOnVpn: Boolean,
        ): PolicyApplyResult {
            lastLockDebugging = lockDebugging
            lastEnforceVpn = enforceAlwaysOnVpn
            return applyResult
        }

        override fun setSystemGrayscale(context: Context, enabled: Boolean) = PolicyApplyResult.Applied(emptySet())

        override fun setPackagesSuspended(
            context: Context,
            packageNames: Collection<String>,
            suspended: Boolean,
        ) = PolicyApplyResult.Applied(packageNames.toSet())
    }

    private fun createVm(
        elapsedMsProvider: () -> Long,
        vpnRunningProvider: () -> Boolean = { false },
        cooldownStore: InMemoryCooldownStore = InMemoryCooldownStore(),
        policyController: FakePolicyController = FakePolicyController(),
        grayscaleEngine: GrayscaleModeEngine = GrayscaleModeEngine(
            accessibilityEnabledReader = { true },
            onConfigurationChanged = {},
        ),
        testName: String,
    ): ShieldViewModel {
        val app = RuntimeEnvironment.getApplication()
        val clock = object : MonotonicClockProvider {
            override fun currentSnapshot() = MonotonicClockSnapshot(elapsedMsProvider(), bootCount = 1)
        }
        return ShieldViewModel(
            application = app,
            policyController = policyController,
            cooldownManager = CooldownLockManager(cooldownStore, clock),
            tamperStateStore = TamperStateStore(app, "tamper_$testName"),
            lockdownStore = LockdownWindowStore(app, "lockdown_$testName"),
            grayscaleEngine = grayscaleEngine,
            lockdownTimeProvider = { TimeOfDay(12, 0) },
            elapsedMsProvider = elapsedMsProvider,
            vpnRunningReader = vpnRunningProvider,
            ioDispatcher = testDispatcher,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `disabling lockdown is gated by CooldownLockManager and can execute once cooldown completes`() = runTest(testDispatcher) {
        var elapsedMs = 1_000L
        val vm = createVm(elapsedMsProvider = { elapsedMs }, testName = "lockdown_gate")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.lockdownWindow.enabled)
        assertTrue(vm.uiState.value.lockdownWindow.targetPackages.isEmpty())

        vm.onToggleLockdown()
        advanceUntilIdle()

        assertTrue("Lockdown must remain enabled during cooldown", vm.uiState.value.lockdownWindow.enabled)
        val locked = vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked
        assertEquals(CooldownProtectedAction.DISABLE_LOCKDOWN, locked.action)

        elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
        vm.refreshAllStatuses()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.cooldownStatus is CooldownLockStatus.ReadyToApply)

        vm.onExecuteApprovedCooldown()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.lockdownWindow.enabled)
        assertEquals(CooldownLockStatus.Idle, vm.uiState.value.cooldownStatus)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `disabling Grayscale and VPN are strictly gated by CooldownLockManager and WEAKEN_SHIELD opens 15m window`() = runTest(testDispatcher) {
        var elapsedMs = 5_000L
        var vpnRunning = false
        val vm = createVm(
            elapsedMsProvider = { elapsedMs },
            vpnRunningProvider = { vpnRunning },
            testName = "vpn_grayscale_gate",
        )
        advanceUntilIdle()

        // 1. Enable targeted media grayscale (safe direction -> immediate)
        vm.onToggleGrayscale()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.grayscaleState.isGrayscaleEnabled)

        // Attempt to disable grayscale -> blocked by 24h cooldown!
        vm.onToggleGrayscale()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.grayscaleState.isGrayscaleEnabled)
        assertEquals(
            CooldownProtectedAction.DISABLE_GRAYSCALE,
            (vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked).action,
        )

        // Cancel pending and simulate VPN running -> attempt to stop VPN -> gated by DISABLE_VPN
        vm.onCancelCooldown()
        advanceUntilIdle()
        vpnRunning = true
        vm.onToggleVpn {}
        advanceUntilIdle()
        assertTrue(vpnRunning)
        assertEquals(
            CooldownProtectedAction.DISABLE_VPN,
            (vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked).action,
        )

        // Cancel, start general WEAKEN_SHIELD 24h cooldown, complete it -> opens 15m modification window!
        vm.onCancelCooldown()
        advanceUntilIdle()
        vm.onStartCooldown24h()
        advanceUntilIdle()
        elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
        vm.onExecuteApprovedCooldown()
        advanceUntilIdle()
        assertEquals(15, vm.uiState.value.modificationWindowRemainingMinutes)

        // Now disabling grayscale succeeds immediately inside the 15-minute modification window
        vm.onToggleGrayscale()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.grayscaleState.isGrayscaleEnabled)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `adding lockdown app is immediate while removing opted-in app requires cooldown`() = runTest(testDispatcher) {
        var elapsedMs = 1_000L
        val vm = createVm(elapsedMsProvider = { elapsedMs }, testName = "optin_apps")
        advanceUntilIdle()

        vm.onToggleLockdownApp("com.android.chrome")
        advanceUntilIdle()
        assertEquals(setOf("com.android.chrome"), vm.uiState.value.lockdownWindow.targetPackages)

        // Protected IME / SystemUI cannot ever be added
        vm.onToggleLockdownApp("com.android.systemui")
        advanceUntilIdle()
        assertFalse("com.android.systemui" in vm.uiState.value.lockdownWindow.targetPackages)

        // Removing opted-in Chrome while lockdown enabled requires cooldown
        vm.onToggleLockdownApp("com.android.chrome")
        advanceUntilIdle()
        assertEquals(setOf("com.android.chrome"), vm.uiState.value.lockdownWindow.targetPackages)
        assertEquals(
            CooldownProtectedAction.EDIT_BLOCKLIST,
            (vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked).action,
        )

        elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
        vm.onExecuteApprovedCooldown()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.lockdownWindow.targetPackages.isEmpty())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `onApplyPolicies passes lockDebugging=true and surfaces PartialFailure details`() = runTest(testDispatcher) {
        val policyController = FakePolicyController(
            applyResult = PolicyApplyResult.PartialFailure(
                appliedRestrictions = setOf("no_safe_boot"),
                failedRestrictions = mapOf("no_debugging_features" to "OEM restriction"),
            ),
        )
        val vm = createVm(
            elapsedMsProvider = { 1_000L },
            policyController = policyController,
            testName = "apply_policies",
        )
        advanceUntilIdle()

        vm.onApplyPolicies()
        advanceUntilIdle()

        assertEquals(true, policyController.lastLockDebugging)
        assertEquals(true, policyController.lastEnforceVpn)
        val feedback = vm.uiState.value.applyFeedback as SpikeFeedback.Partial
        assertEquals(1, feedback.appliedCount)
        assertEquals(1, feedback.failedCount)
        assertTrue(feedback.failureDetails.contains("no_debugging_features"))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `rescue session preserves elapsed timer across mode switch and blocks close until completed`() = runTest(testDispatcher) {
        val vm = createVm(elapsedMsProvider = { 1_000L }, testName = "rescue")
        advanceUntilIdle()

        vm.onStartRescue(RescueMode.BREATHING_4_7_8)
        repeat(15) { vm.onTickRescueSecond() }
        vm.onSwitchRescueMode(RescueMode.PHYSICAL_40_STEPS)
        assertEquals(15, vm.uiState.value.activeRescueSession!!.elapsedSeconds)

        vm.onCloseRescueIfCompleted()
        assertNotNull(vm.uiState.value.activeRescueSession)

        vm.onRecordRescueSteps(40)
        assertTrue(vm.uiState.value.activeRescueSession!!.isCompleted)
        vm.onCloseRescueIfCompleted()
        assertNull(vm.uiState.value.activeRescueSession)
    }
}
