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
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.hisn.recovery.domain.RescueMode
import org.junit.After
import org.junit.Assert.assertEquals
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
        ) = PolicyApplyResult.Applied(emptySet())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `disabling lockdown is gated by CooldownLockManager and can execute once cooldown completes`() = runTest(testDispatcher) {
        val app = RuntimeEnvironment.getApplication()
        var elapsedMs = 1_000L
        val clock = object : MonotonicClockProvider {
            override fun currentSnapshot() = MonotonicClockSnapshot(elapsedMs, bootCount = 1)
        }
        val cooldownManager = CooldownLockManager(InMemoryCooldownStore(), clock)
        val policyController = FakePolicyController()

        val vm = ShieldViewModel(
            application = app,
            policyController = policyController,
            cooldownManager = cooldownManager,
            ioDispatcher = testDispatcher,
        )

        // Default lockdown window is enabled -> attempting to disable must start 24h cooldown!
        assertTrue(vm.uiState.value.lockdownWindow.enabled)
        vm.onToggleLockdown()
        advanceUntilIdle()

        assertTrue("Lockdown must remain enabled during cooldown", vm.uiState.value.lockdownWindow.enabled)
        val locked = vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked
        assertEquals(CooldownProtectedAction.DISABLE_LOCKDOWN, locked.action)

        // Advance monotonic clock 24h -> ReadyToApply -> execute approved change disables lockdown
        elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
        vm.refreshAllStatuses()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.cooldownStatus is CooldownLockStatus.ReadyToApply)

        vm.onExecuteApprovedCooldown()
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.lockdownWindow.enabled)
        assertEquals(CooldownLockStatus.Idle, vm.uiState.value.cooldownStatus)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `onApplyPolicies passes lockDebugging=true and surfaces PartialFailure details`() = runTest(testDispatcher) {
        val app = RuntimeEnvironment.getApplication()
        val policyController = FakePolicyController(
            applyResult = PolicyApplyResult.PartialFailure(
                appliedRestrictions = setOf("no_safe_boot"),
                failedRestrictions = mapOf("no_debugging_features" to "OEM restriction"),
            ),
        )
        val vm = ShieldViewModel(
            application = app,
            policyController = policyController,
            cooldownManager = CooldownLockManager(
                InMemoryCooldownStore(),
                object : MonotonicClockProvider {
                    override fun currentSnapshot() = MonotonicClockSnapshot(1_000L, 1)
                },
            ),
            ioDispatcher = testDispatcher,
        )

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
    fun `rescue session cannot be closed until completed`() = runTest(testDispatcher) {
        val app = RuntimeEnvironment.getApplication()
        val vm = ShieldViewModel(
            application = app,
            policyController = FakePolicyController(),
            cooldownManager = CooldownLockManager(
                InMemoryCooldownStore(),
                object : MonotonicClockProvider {
                    override fun currentSnapshot() = MonotonicClockSnapshot(1_000L, 1)
                },
            ),
            ioDispatcher = testDispatcher,
        )

        vm.onStartRescue(RescueMode.PHYSICAL_40_STEPS)
        assertNotNull(vm.uiState.value.activeRescueSession)

        // Attempt premature close -> must stay open
        vm.onCloseRescueIfCompleted()
        assertNotNull(vm.uiState.value.activeRescueSession)

        // Complete 40 steps -> now close succeeds
        vm.onRecordRescueSteps(40)
        assertTrue(vm.uiState.value.activeRescueSession!!.isCompleted)
        vm.onCloseRescueIfCompleted()
        assertNull(vm.uiState.value.activeRescueSession)
    }
}
