package org.hisn.app

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.hisn.core.data.HisnRecoveryVault
import org.hisn.core.data.security.CompanionSecretStore
import org.hisn.core.engine.MonotonicClockProvider
import org.hisn.core.engine.MonotonicClockSnapshot
import org.hisn.core.engine.cooldown.CompanionCooldownGate
import org.hisn.core.engine.cooldown.CooldownLockManager
import org.hisn.core.engine.cooldown.CooldownLockRecord
import org.hisn.core.engine.cooldown.CooldownLockStatus
import org.hisn.core.engine.cooldown.CooldownLockStore
import org.hisn.core.engine.cooldown.CooldownProtectedAction
import org.hisn.core.engine.cooldown.SharedPrefsCompanionGateStore
import org.hisn.core.engine.lockdown.LockdownWindowStore
import org.hisn.core.engine.lockdown.TimeOfDay
import org.hisn.core.engine.policy.FortressPolicyController
import org.hisn.core.engine.policy.FortressPolicyStatus
import org.hisn.core.engine.policy.PolicyApplyResult
import org.hisn.core.engine.tamper.TamperStateStore
import org.hisn.recovery.domain.ProactiveRecommendation
import org.hisn.recovery.domain.RescueMode
import org.hisn.recovery.domain.companion.CompanionApprovalCodeGenerator
import org.hisn.recovery.domain.companion.CompanionPairingSecret
import org.hisn.recovery.domain.companion.CompanionSignalType
import org.hisn.vision.shield.GenderTarget
import org.hisn.vision.shield.GrayscaleModeEngine
import org.hisn.vision.shield.VisionAppScope
import org.hisn.vision.shield.ai.VisionBlurStyle
import org.hisn.vision.shield.gender.GenderVisionActivationMode
import org.hisn.vision.shield.gender.GenderVisionEngine
import org.hisn.vision.shield.gender.GenderVisionStore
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
        val cooldownManager = CooldownLockManager(cooldownStore, clock)
        return ShieldViewModel(
            application = app,
            policyController = policyController,
            cooldownManager = cooldownManager,
            tamperStateStore = TamperStateStore(app, "tamper_$testName"),
            lockdownStore = LockdownWindowStore(app, "lockdown_$testName"),
            grayscaleEngine = grayscaleEngine,
            lockdownTimeProvider = { TimeOfDay(12, 0) },
            elapsedMsProvider = elapsedMsProvider,
            vpnRunningReader = vpnRunningProvider,
            ioDispatcher = testDispatcher,
            companionGate = CompanionCooldownGate(
                cooldownLockManager = cooldownManager,
                gateStore = SharedPrefsCompanionGateStore(app, "gate_$testName"),
                challengeIdGenerator = { 518294 },
            ),
            vaultOpener = null,
        )
    }

    private class InMemoryCompanionSecretStore : CompanionSecretStore {
        private var secret: CompanionPairingSecret? = null
        override fun loadSecret(): CompanionPairingSecret? = secret
        override fun saveSecret(secret: CompanionPairingSecret) {
            this.secret = secret
        }
        override fun clearSecret() {
            secret = null
        }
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

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `companion approval blocks ReadyToApply bypass via toggle buttons and disabling approval requires cooldown`() = runTest(testDispatcher) {
        var elapsedMs = 1_000L
        val app = RuntimeEnvironment.getApplication()
        val clock = object : MonotonicClockProvider {
            override fun currentSnapshot() = MonotonicClockSnapshot(elapsedMs, bootCount = 1)
        }
        val cooldownManager = CooldownLockManager(InMemoryCooldownStore(), clock)
        val userSecretStore = InMemoryCompanionSecretStore()
        val companionSecretStore = InMemoryCompanionSecretStore()
        val viewModelStore = ViewModelStore()
        val vm = ShieldViewModel(
            application = app,
            policyController = FakePolicyController(),
            cooldownManager = cooldownManager,
            tamperStateStore = TamperStateStore(app, "tamper_companion_gate"),
            lockdownStore = LockdownWindowStore(app, "lockdown_companion_gate"),
            grayscaleEngine = GrayscaleModeEngine(
                accessibilityEnabledReader = { true },
                onConfigurationChanged = {},
            ),
            lockdownTimeProvider = { TimeOfDay(12, 0) },
            elapsedMsProvider = { elapsedMs },
            vpnRunningReader = { false },
            ioDispatcher = testDispatcher,
            companionGate = CompanionCooldownGate(
                cooldownLockManager = cooldownManager,
                gateStore = SharedPrefsCompanionGateStore(app, "gate_companion_gate"),
                challengeIdGenerator = { 731942 },
            ),
            vaultOpener = { ctx, _ -> HisnRecoveryVault.openInMemoryForTesting(ctx, userSecretStore) },
        )
        viewModelStore.put("test_vm", vm)
        try {
            awaitUntil(testDispatcher) { vm.phase2State.value.isDbReady }
            assertTrue(vm.phase2State.value.isDbReady)

            // Pair & require companion approval
            vm.onGenerateCompanionPairing()
            awaitUntil(testDispatcher) { vm.phase2State.value.pairingStatus.isPaired }
            val pairingCode = vm.phase2State.value.currentPairingCode!!
            vm.onToggleRequireCompanionApproval(true)
            awaitUntil(testDispatcher) {
                vm.uiState.value.requireCompanionApproval &&
                    vm.phase2State.value.pairingStatus.requireApprovalForUnlock
            }
            assertTrue(vm.uiState.value.requireCompanionApproval)

            // Attempting to disable companion approval or unpair immediately must be blocked behind 24h cooldown!
            vm.onToggleRequireCompanionApproval(false)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.requireCompanionApproval)
            assertEquals(R.string.companion_disable_requires_cooldown, vm.phase2State.value.companionErrorRes)
            assertTrue(vm.uiState.value.cooldownStatus is CooldownLockStatus.Locked)

            vm.onUnpairCompanion()
            advanceUntilIdle()
            assertTrue(vm.phase2State.value.pairingStatus.isPaired)

            // Enable grayscale then start DISABLE_GRAYSCALE cooldown, advance 24h
            vm.onCancelCooldown()
            advanceUntilIdle()
            vm.onToggleGrayscale()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.grayscaleState.isGrayscaleEnabled)
            vm.onToggleGrayscale()
            advanceUntilIdle()
            elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
            vm.refreshAllStatuses()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.cooldownStatus is CooldownLockStatus.ReadyToApply)

            // Tapping disable grayscale or onExecuteApprovedCooldown directly MUST NOT bypass companion code!
            vm.onToggleGrayscale()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.grayscaleState.isGrayscaleEnabled)
            assertEquals(R.string.cooldown_unlock_code_required, vm.uiState.value.cooldownUnlockMessageRes)

            vm.onExecuteApprovedCooldown()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.grayscaleState.isGrayscaleEnabled)

            // Same-device decrypt must be blocked when requireApprovalForUnlock is enabled
            vm.onEmitCompanionSignal(CompanionSignalType.UNLOCK_APPROVAL_REQUEST)
            awaitUntil(testDispatcher) { vm.phase2State.value.lastGeneratedSignal != null }
            val token = vm.phase2State.value.lastGeneratedSignal!!.encodedToken
            vm.onDecryptCompanionToken(token)
            advanceUntilIdle()
            assertEquals(R.string.companion_decoder_locked_notice, vm.phase2State.value.companionErrorRes)

            // Companion device (separate store) decrypts token and derives the real 6-digit approval code
            val friendVault = HisnRecoveryVault.openInMemoryForTesting(app, companionSecretStore)
            try {
                friendVault.companionRepository.pairWithCode(pairingCode)
                val decoded = friendVault.companionRepository.decryptIncomingToken(token)
                val approvalCode = friendVault.companionRepository.deriveApprovalCodeForCompanion(decoded.challengeId)

                vm.onVerifyAndExecuteApprovedCooldown(approvalCode)
                advanceUntilIdle()
                assertFalse(vm.uiState.value.grayscaleState.isGrayscaleEnabled)
                assertEquals(R.string.cooldown_unlock_success, vm.uiState.value.cooldownUnlockMessageRes)
            } finally {
                friendVault.close()
            }
        } finally {
            viewModelStore.clear()
        }
    }

    private fun awaitUntil(
        dispatcher: kotlinx.coroutines.test.TestDispatcher,
        timeoutMs: Long = 15_000L,
        condition: () -> Boolean,
    ) {
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition() && System.nanoTime() < deadlineNs) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            dispatcher.scheduler.advanceUntilIdle()
            if (!condition()) {
                Thread.sleep(10L)
            }
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue("Timed out waiting for async ViewModel/Room condition", condition())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `vault open failure surfaces error state and recommendation PREPARE_DOPAMINE_ALTERNATIVES signals UI`() = runTest(testDispatcher) {
        val app = RuntimeEnvironment.getApplication()
        val clock = object : MonotonicClockProvider {
            override fun currentSnapshot() = MonotonicClockSnapshot(1_000L, bootCount = 1)
        }
        val cooldownManager = CooldownLockManager(InMemoryCooldownStore(), clock)
        val vm = ShieldViewModel(
            application = app,
            policyController = FakePolicyController(),
            cooldownManager = cooldownManager,
            tamperStateStore = TamperStateStore(app, "tamper_vault_err"),
            lockdownStore = LockdownWindowStore(app, "lockdown_vault_err"),
            grayscaleEngine = GrayscaleModeEngine(
                accessibilityEnabledReader = { true },
                onConfigurationChanged = {},
            ),
            lockdownTimeProvider = { TimeOfDay(12, 0) },
            elapsedMsProvider = { 1_000L },
            vpnRunningReader = { false },
            ioDispatcher = testDispatcher,
            companionGate = CompanionCooldownGate(
                cooldownLockManager = cooldownManager,
                gateStore = SharedPrefsCompanionGateStore(app, "gate_vault_err"),
                challengeIdGenerator = { 111222 },
            ),
            vaultOpener = { _, _ -> throw IllegalStateException("Keystore unavailable") },
        )
        advanceUntilIdle()

        assertFalse(vm.phase2State.value.isDbReady)
        assertEquals(R.string.recovery_db_error, vm.phase2State.value.vaultErrorRes)

        vm.onApplyRecommendation(ProactiveRecommendation.PREPARE_DOPAMINE_ALTERNATIVES) {}
        assertEquals(1, vm.phase2State.value.scrollToDopamineSignal)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `gender vision flow requires overlay then capture consent, and disabling or narrowing is gated by 24h cooldown`() = runTest(testDispatcher) {
        var elapsedMs = 1_000L
        val app = RuntimeEnvironment.getApplication()
        val clock = object : MonotonicClockProvider {
            override fun currentSnapshot() = MonotonicClockSnapshot(elapsedMs, bootCount = 1)
        }
        val cooldownManager = CooldownLockManager(InMemoryCooldownStore(), clock)
        var overlayGranted = false
        val genderStore = GenderVisionStore(app, "gender_vm_test")
        val genderEngine = GenderVisionEngine(
            context = app,
            store = genderStore,
            overlayPermissionReader = { overlayGranted },
            captureConsentIntentFactory = { android.content.Intent("test.consent.ACTION") },
        )

        val vm = ShieldViewModel(
            application = app,
            policyController = FakePolicyController(),
            cooldownManager = cooldownManager,
            tamperStateStore = TamperStateStore(app, "tamper_gender_vm"),
            lockdownStore = LockdownWindowStore(app, "lockdown_gender_vm"),
            grayscaleEngine = GrayscaleModeEngine(
                accessibilityEnabledReader = { true },
                onConfigurationChanged = {},
            ),
            genderVisionEngine = genderEngine,
            lockdownTimeProvider = { TimeOfDay(12, 0) },
            elapsedMsProvider = { elapsedMs },
            vpnRunningReader = { false },
            ioDispatcher = testDispatcher,
            companionGate = CompanionCooldownGate(
                cooldownLockManager = cooldownManager,
                gateStore = SharedPrefsCompanionGateStore(app, "gate_gender_vm"),
                challengeIdGenerator = { 555666 },
            ),
            vaultOpener = null,
        )
        try {
            advanceUntilIdle()
            assertEquals(GenderVisionActivationMode.DISABLED, vm.uiState.value.genderVisionState.activationMode)

            // 1. Missing overlay permission -> launches overlay settings intent
            var overlayLaunched = false
            var consentLaunched = false
            vm.onRequestStartGenderVision(
                launchOverlayPermission = { overlayLaunched = true },
                launchCaptureConsent = { consentLaunched = true },
            )
            advanceUntilIdle()
            assertTrue(overlayLaunched)
            assertFalse(consentLaunched)
            assertEquals(
                GenderVisionActivationMode.NEEDS_OVERLAY_PERMISSION,
                vm.uiState.value.genderVisionState.activationMode,
            )

            // 2. Grant overlay -> launches screen capture consent intent
            overlayGranted = true
            vm.refreshAllStatuses()
            advanceUntilIdle()
            assertEquals(
                GenderVisionActivationMode.NEEDS_CAPTURE_CONSENT,
                vm.uiState.value.genderVisionState.activationMode,
            )

            overlayLaunched = false
            vm.onRequestStartGenderVision(
                launchOverlayPermission = { overlayLaunched = true },
                launchCaptureConsent = { consentLaunched = true },
            )
            advanceUntilIdle()
            assertFalse(overlayLaunched)
            assertTrue(consentLaunched)

            // 3. Grant capture consent -> active immediately (safe direction)
            vm.onScreenCaptureConsentResult(android.app.Activity.RESULT_OK, android.content.Intent("granted"))
            advanceUntilIdle()
            assertTrue(vm.uiState.value.genderVisionState.isActive)
            assertEquals(
                GenderVisionActivationMode.ACTIVE_TARGETED_BLUR,
                vm.uiState.value.genderVisionState.activationMode,
            )

            // 4. Widening to BOTH, switching blur style, and tuning HaramBlur controls are immediate
            vm.onSelectGenderTarget(GenderTarget.BOTH)
            vm.onSelectVisionBlurStyle(VisionBlurStyle.FULL_SCREEN)
            vm.onSetVisionBlurAmountPx(35)
            vm.onSetVisionStrictnessPercent(80)
            vm.onSetVisionGrayscaleBlur(false)
            advanceUntilIdle()
            assertEquals(GenderTarget.BOTH, vm.uiState.value.genderVisionState.target)
            assertEquals(VisionBlurStyle.FULL_SCREEN, vm.uiState.value.genderVisionState.blurStyle)
            assertEquals(35, vm.uiState.value.genderVisionState.blurAmountPx)
            assertEquals(80, vm.uiState.value.genderVisionState.strictnessPercent)
            assertFalse(vm.uiState.value.genderVisionState.grayscaleBlur)

            // 5. Narrowing from BOTH to FEMALE while active MUST trigger 24h cooldown
            vm.onSelectGenderTarget(GenderTarget.FEMALE)
            advanceUntilIdle()
            assertEquals(GenderTarget.BOTH, vm.uiState.value.genderVisionState.target)
            val lock1 = vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked
            assertEquals(CooldownProtectedAction.DISABLE_GENDER_VISION, lock1.action)

            // Cancel and test stopping gender shield -> also gated behind 24h cooldown
            vm.onCancelCooldown()
            advanceUntilIdle()
            vm.onStopGenderVision()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.genderVisionState.isActive)
            val lock2 = vm.uiState.value.cooldownStatus as CooldownLockStatus.Locked
            assertEquals(CooldownProtectedAction.DISABLE_GENDER_VISION, lock2.action)

            // Advance monotonic clock by 24h -> executes stop cleanly
            elapsedMs += 24L * CooldownLockManager.MILLIS_PER_HOUR
            vm.refreshAllStatuses()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.cooldownStatus is CooldownLockStatus.ReadyToApply)

            vm.onExecuteApprovedCooldown()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.genderVisionState.isActive)
            assertEquals(GenderVisionActivationMode.DISABLED, vm.uiState.value.genderVisionState.activationMode)

            // 6. While inactive, adding/removing excluded apps works immediately
            vm.onToggleGenderExcludedApp("org.videolan.vlc")
            advanceUntilIdle()
            val scope = vm.uiState.value.genderVisionState.appScope as VisionAppScope.ExcludePackages
            assertTrue("org.videolan.vlc" in scope.excluded)
        } finally {
            genderEngine.stopGenderShield()
        }
    }
}
