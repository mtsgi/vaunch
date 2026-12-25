package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * HomeTargetCore のフレームワーク非依存ロジック（候補選択の決定論的優先順位、リゾルバ／自パッケージ除外、
 * 代表ランチャー Activity 選択、ホスト Activity 適格判定、手動指定 APP_NOT_FOUND 時の最大 1 回フォールバック）を検証する。
 *
 * 注意: 実際の Android PackageManager / LauncherApps / <queries> による端末上の候補検出挙動は
 * Android 実機検証で確認する必要がある。
 */
class HomeTargetCoreTest {
    @Test
    fun isSystemResolverComponent_identifiesAndroidResolversAndInvalidPackages() {
        assertTrue(HomeTargetCore.isSystemResolverComponent(null, "com.example.Main"))
        assertTrue(HomeTargetCore.isSystemResolverComponent("", "com.example.Main"))
        assertTrue(HomeTargetCore.isSystemResolverComponent("android", "com.android.internal.app.ResolverActivity"))
        assertTrue(HomeTargetCore.isSystemResolverComponent("com.android.intentresolver", "com.android.intentresolver.ChooserActivity"))
        assertTrue(HomeTargetCore.isSystemResolverComponent("com.oem.picker", "com.oem.picker.ResolverActivity"))
        assertTrue(HomeTargetCore.isSystemResolverComponent("com.oem.picker", "IntentForwarderActivity"))
        assertFalse(HomeTargetCore.isSystemResolverComponent("com.example.clock", "com.example.clock.MainActivity"))
        assertFalse(HomeTargetCore.isSystemResolverComponent("com.example.calendar", "com.example.calendar.LaunchActivity"))
    }

    @Test
    fun selectPrimaryLauncherComponent_prefersMatchedThenPackageLaunchThenDeterministicFirst() {
        val launchable = listOf(
            "com.example.cal/.SecondaryActivity",
            "com.example.cal/.AlphaActivity",
            "com.example.cal/.MainActivity",
        )

        // 1. Matched activity is itself launchable -> preferred
        assertEquals(
            "com.example.cal/.SecondaryActivity",
            HomeTargetCore.selectPrimaryLauncherComponent(
                launchableComponents = launchable,
                matchedActivityComponent = "com.example.cal/.SecondaryActivity",
                packageLaunchComponent = "com.example.cal/.MainActivity",
            ),
        )

        // 2. Matched activity is non-launcher handler (e.g. HandleApiCalls) -> package launch activity preferred
        assertEquals(
            "com.example.cal/.MainActivity",
            HomeTargetCore.selectPrimaryLauncherComponent(
                launchableComponents = launchable,
                matchedActivityComponent = "com.example.cal/.HandleApiCalls",
                packageLaunchComponent = "com.example.cal/.MainActivity",
            ),
        )

        // 3. Neither matched nor getLaunchIntentForPackage in list -> deterministic alphabetical first
        assertEquals(
            "com.example.cal/.AlphaActivity",
            HomeTargetCore.selectPrimaryLauncherComponent(
                launchableComponents = launchable,
                matchedActivityComponent = "com.example.cal/.HandleApiCalls",
                packageLaunchComponent = null,
            ),
        )

        // 4. No launchable main activity (disabled / headless) -> null (never fall back to direct alarm screen)
        assertNull(
            HomeTargetCore.selectPrimaryLauncherComponent(
                launchableComponents = emptyList(),
                matchedActivityComponent = "com.example.clock/.HandleApiCalls",
                packageLaunchComponent = null,
            ),
        )
    }

    @Test
    fun selectAutoCandidate_appliesTierDefaultSystemDeterministicPriorityAndExclusions() {
        val selfPkg = "com.mtsgi.vaunch"

        // Self package and system resolver are excluded
        val excludedOnly = HomeTargetCore.selectAutoCandidate(
            candidates = listOf(
                ResolvedTargetCandidate(selfPkg, "$selfPkg/.MainActivity", 0, true, false),
                ResolvedTargetCandidate("android", "android/com.android.internal.app.ResolverActivity", 0, true, true),
                ResolvedTargetCandidate("com.android.intentresolver", "com.android.intentresolver/.ChooserActivity", 0, true, true),
            ),
            selfPackageName = selfPkg,
        )
        assertNull(excludedOnly.selected)
        assertEquals(0, excludedOnly.candidateCount)

        // 1. OS default resolved beats system app and lower alphabetical package within same tier
        val defaultBeatsSystem = HomeTargetCore.selectAutoCandidate(
            candidates = listOf(
                ResolvedTargetCandidate("com.aaa.sysclock", "com.aaa.sysclock/.Main", 0, false, true),
                ResolvedTargetCandidate("com.zzz.userclock", "com.zzz.userclock/.Main", 0, true, false),
            ),
            selfPackageName = selfPkg,
        )
        assertEquals("com.zzz.userclock/.Main", defaultBeatsSystem.selected?.componentName)
        assertEquals(2, defaultBeatsSystem.candidateCount)

        // 2. Without OS default, system app beats non-system app
        val systemBeatsUser = HomeTargetCore.selectAutoCandidate(
            candidates = listOf(
                ResolvedTargetCandidate("com.aaa.userclock", "com.aaa.userclock/.Main", 0, false, false),
                ResolvedTargetCandidate("com.zzz.sysclock", "com.zzz.sysclock/.Main", 0, false, true),
            ),
            selfPackageName = selfPkg,
        )
        assertEquals("com.zzz.sysclock/.Main", systemBeatsUser.selected?.componentName)

        // 3. Same rank -> deterministic (packageName, componentName) regardless of input order
        val c1 = ResolvedTargetCandidate("com.beta.cal", "com.beta.cal/.Main", 0, false, true)
        val c2 = ResolvedTargetCandidate("com.alpha.cal", "com.alpha.cal/.Main", 0, false, true)
        val orderA = HomeTargetCore.selectAutoCandidate(listOf(c1, c2), selfPkg)
        val orderB = HomeTargetCore.selectAutoCandidate(listOf(c2, c1), selfPkg)
        assertEquals("com.alpha.cal/.Main", orderA.selected?.componentName)
        assertEquals(orderA.selected?.componentName, orderB.selected?.componentName)

        // 4. Higher specificity tier (tier 0) wins over fallback tier (tier 1) even if tier 1 has default
        val tierPreference = HomeTargetCore.selectAutoCandidate(
            candidates = listOf(
                ResolvedTargetCandidate("com.tier1.default", "com.tier1.default/.Main", 1, true, true),
                ResolvedTargetCandidate("com.tier0.app", "com.tier0.app/.Main", 0, false, false),
            ),
            selfPackageName = selfPkg,
        )
        assertEquals("com.tier0.app/.Main", tierPreference.selected?.componentName)

        // 5. Duplicate components merge tier/default/system flags
        val merged = HomeTargetCore.selectAutoCandidate(
            candidates = listOf(
                ResolvedTargetCandidate("com.dup.clock", "com.dup.clock/.Main", 1, false, false),
                ResolvedTargetCandidate("com.dup.clock", "com.dup.clock/.Main", 0, true, false),
                ResolvedTargetCandidate("com.other.clock", "com.other.clock/.Main", 0, false, true),
            ),
            selfPackageName = selfPkg,
        )
        assertEquals("com.dup.clock/.Main", merged.selected?.componentName)
        assertEquals(2, merged.candidateCount)
    }

    @Test
    fun isHostActivityEligibleForUserLaunch_requiresResumedFocusedAndAliveActivity() {
        assertTrue(
            HomeTargetCore.isHostActivityEligibleForUserLaunch(
                isAvailable = true,
                isFinishing = false,
                isDestroyed = false,
                isResumed = true,
                hasWindowFocus = true,
            ),
        )
        // STARTED-only without RESUMED or without window focus is rejected
        assertFalse(
            HomeTargetCore.isHostActivityEligibleForUserLaunch(
                isAvailable = true,
                isFinishing = false,
                isDestroyed = false,
                isResumed = false,
                hasWindowFocus = true,
            ),
        )
        assertFalse(
            HomeTargetCore.isHostActivityEligibleForUserLaunch(
                isAvailable = true,
                isFinishing = false,
                isDestroyed = false,
                isResumed = true,
                hasWindowFocus = false,
            ),
        )
        assertFalse(
            HomeTargetCore.isHostActivityEligibleForUserLaunch(
                isAvailable = true,
                isFinishing = true,
                isDestroyed = false,
                isResumed = true,
                hasWindowFocus = true,
            ),
        )
        assertFalse(
            HomeTargetCore.isHostActivityEligibleForUserLaunch(
                isAvailable = false,
                isFinishing = false,
                isDestroyed = false,
                isResumed = true,
                hasWindowFocus = true,
            ),
        )
    }

    @Test
    fun executeHomeTargetLaunchPlan_launchesManualWhenAvailableAndFallsBackAtMostOnceOnNotFound() {
        val launched = mutableListOf<String>()
        var autoResolveCalls = 0

        // 1. Manual component exists and succeeds -> launches manual without touching auto resolution
        val manualOk = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.custom.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = {
                if (it == "com.custom.clock/.Main") {
                    ComponentExistenceCheckOutcome.Exists
                } else {
                    ComponentExistenceCheckOutcome.NotFound
                }
            },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(null, 0)
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(
            HomeTargetLaunchOutcome.Success(
                mode = HomeTargetLaunchMode.MANUAL,
                componentName = "com.custom.clock/.Main",
                candidateCount = 1,
                signalTier = -1,
            ),
            manualOk,
        )
        assertEquals(listOf("com.custom.clock/.Main"), launched)
        assertEquals(0, autoResolveCalls)

        // 2. Manual component confirmed missing (NotFound) at check time -> single fallback to auto
        launched.clear()
        autoResolveCalls = 0
        val missingFallback = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.removed.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = { ComponentExistenceCheckOutcome.NotFound },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, true, true),
                    candidateCount = 1,
                )
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(
            HomeTargetLaunchOutcome.Success(
                mode = HomeTargetLaunchMode.FALLBACK_AUTO,
                componentName = "com.sys.clock/.Main",
                candidateCount = 1,
                signalTier = 0,
            ),
            missingFallback,
        )
        assertEquals(1, autoResolveCalls)
        assertEquals(listOf("com.sys.clock/.Main"), launched)

        // 3. Manual exists during check, but disappears right before startMainActivity (APP_NOT_FOUND) -> falls back once
        launched.clear()
        autoResolveCalls = 0
        val raceFallback = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.raced.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = { ComponentExistenceCheckOutcome.Exists },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, false, true),
                    candidateCount = 1,
                )
            },
            startComponent = { comp ->
                launched.add(comp)
                if (comp == "com.raced.clock/.Main") {
                    ComponentLaunchOutcome.Failure("APP_NOT_FOUND", "Disappeared", "ActivityNotFoundException")
                } else {
                    ComponentLaunchOutcome.Success
                }
            },
        )
        assertEquals(
            HomeTargetLaunchOutcome.Success(
                mode = HomeTargetLaunchMode.FALLBACK_AUTO,
                componentName = "com.sys.clock/.Main",
                candidateCount = 1,
                signalTier = 0,
            ),
            raceFallback,
        )
        assertEquals(1, autoResolveCalls)
        assertEquals(listOf("com.raced.clock/.Main", "com.sys.clock/.Main"), launched)

        // 4. Even if fallback auto also fails with APP_NOT_FOUND -> never loops (at most 1 fallback)
        autoResolveCalls = 0
        val doubleNotFound = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.raced.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = { ComponentExistenceCheckOutcome.Exists },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, false, true),
                    candidateCount = 1,
                )
            },
            startComponent = {
                ComponentLaunchOutcome.Failure("APP_NOT_FOUND", "Gone", "ActivityNotFoundException")
            },
        )
        assertEquals(1, autoResolveCalls)
        assertTrue(doubleNotFound is HomeTargetLaunchOutcome.Failure)
        assertEquals("APP_NOT_FOUND", (doubleNotFound as HomeTargetLaunchOutcome.Failure).code)
        assertEquals(HomeTargetLaunchMode.FALLBACK_AUTO, doubleNotFound.mode)

        // 5. Manual exists but fails with SECURITY_ERROR -> does NOT fallback to another app
        autoResolveCalls = 0
        val securityErr = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.locked.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = { ComponentExistenceCheckOutcome.Exists },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, false, true),
                    candidateCount = 1,
                )
            },
            startComponent = {
                ComponentLaunchOutcome.Failure("SECURITY_ERROR", "Denied", "SecurityException")
            },
        )
        assertEquals(0, autoResolveCalls)
        assertTrue(securityErr is HomeTargetLaunchOutcome.Failure)
        assertEquals("SECURITY_ERROR", (securityErr as HomeTargetLaunchOutcome.Failure).code)
        assertEquals(HomeTargetLaunchMode.MANUAL, securityErr.mode)

        // 6. Host loses focus before startComponent -> aborted with ACTIVITY_NOT_FOREGROUND without launching
        launched.clear()
        val unfocused = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = null,
            isHostEligible = { false },
            checkComponentExists = { ComponentExistenceCheckOutcome.NotFound },
            resolveAutoTarget = {
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, true, true),
                    candidateCount = 1,
                )
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertTrue(launched.isEmpty())
        assertTrue(unfocused is HomeTargetLaunchOutcome.Failure)
        assertEquals("ACTIVITY_NOT_FOREGROUND", (unfocused as HomeTargetLaunchOutcome.Failure).code)

        // 7. No auto candidate -> NO_CANDIDATE
        val noCandidate = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = null,
            isHostEligible = { true },
            checkComponentExists = { ComponentExistenceCheckOutcome.NotFound },
            resolveAutoTarget = { AutoTargetResolution(null, 0) },
            startComponent = { ComponentLaunchOutcome.Success },
        )
        assertTrue(noCandidate is HomeTargetLaunchOutcome.Failure)
        assertEquals("NO_CANDIDATE", (noCandidate as HomeTargetLaunchOutcome.Failure).code)
        assertEquals(HomeTargetLaunchMode.AUTO, noCandidate.mode)
    }

    @Test
    fun executeHomeTargetLaunchPlan_doesNotFallbackWhenExistenceCheckErrorsOrThrows() {
        var autoResolveCalls = 0
        val launched = mutableListOf<String>()

        // 1. Explicit SecurityException error outcome from checkComponentExists -> SECURITY_ERROR, no fallback
        val explicitSecErr = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.custom.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = {
                ComponentExistenceCheckOutcome.Error(
                    code = "SECURITY_ERROR",
                    message = "Permission denied (SecurityException).",
                    errorType = "SecurityException",
                )
            },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, true, true),
                    candidateCount = 1,
                )
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(0, autoResolveCalls)
        assertTrue(launched.isEmpty())
        assertTrue(explicitSecErr is HomeTargetLaunchOutcome.Failure)
        assertEquals("SECURITY_ERROR", (explicitSecErr as HomeTargetLaunchOutcome.Failure).code)
        assertEquals(HomeTargetLaunchMode.MANUAL, explicitSecErr.mode)
        assertEquals("SecurityException", explicitSecErr.errorType)

        // 2. Direct SecurityException thrown by checkComponentExists -> SECURITY_ERROR, no fallback
        val thrownSecErr = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.custom.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = { throw SecurityException("restricted profile") },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(null, 0)
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(0, autoResolveCalls)
        assertTrue(launched.isEmpty())
        assertTrue(thrownSecErr is HomeTargetLaunchOutcome.Failure)
        assertEquals("SECURITY_ERROR", (thrownSecErr as HomeTargetLaunchOutcome.Failure).code)
        assertEquals(HomeTargetLaunchMode.MANUAL, thrownSecErr.mode)

        // 3. Transient system error thrown by checkComponentExists -> TARGET_CHECK_FAILED, no fallback
        val thrownSystemErr = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.custom.clock/.Main",
            isHostEligible = { true },
            checkComponentExists = { throw IllegalStateException("binder busy") },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(null, 0)
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(0, autoResolveCalls)
        assertTrue(launched.isEmpty())
        assertTrue(thrownSystemErr is HomeTargetLaunchOutcome.Failure)
        assertEquals("TARGET_CHECK_FAILED", (thrownSystemErr as HomeTargetLaunchOutcome.Failure).code)
        assertEquals(HomeTargetLaunchMode.MANUAL, thrownSystemErr.mode)
        assertEquals("IllegalStateException", thrownSystemErr.errorType)
    }

    @Test
    fun cancelGateAndLaunchPlan_abortBeforeStartingExternalActivityWhenCancelled() {
        val gate = HomeTargetLaunchCancelGate()
        val epoch0 = gate.snapshotEpoch()

        assertFalse(gate.isCancelled(requestId = 1L, startEpoch = epoch0))
        // Cancelling request 1 cancels request 1 even if checked later, without cancelling request 2
        gate.cancelUpTo(1L)
        assertTrue(gate.isCancelled(requestId = 1L, startEpoch = epoch0))
        assertFalse(gate.isCancelled(requestId = 2L, startEpoch = epoch0))

        // Native cancelAll (e.g. explicit HOME Intent) cancels in-flight epoch0 request 2
        gate.cancelAll()
        assertTrue(gate.isCancelled(requestId = 2L, startEpoch = epoch0))
        val epoch1 = gate.snapshotEpoch()
        assertFalse(gate.isCancelled(requestId = 3L, startEpoch = epoch1))

        // Plan cancelled during auto candidate resolution -> NEVER invokes startComponent
        val launched = mutableListOf<String>()
        var cancelledMidFlight = false
        val cancelledAuto = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = null,
            isHostEligible = { true },
            isCancelled = { cancelledMidFlight },
            checkComponentExists = { ComponentExistenceCheckOutcome.NotFound },
            resolveAutoTarget = {
                // Simulate user opening Settings / Drawer / HOME while resolving candidates
                cancelledMidFlight = true
                AutoTargetResolution(
                    selected = ResolvedTargetCandidate("com.sys.clock", "com.sys.clock/.Main", 0, true, true),
                    candidateCount = 1,
                )
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertTrue(launched.isEmpty())
        assertTrue(cancelledAuto is HomeTargetLaunchOutcome.Failure)
        assertEquals("LAUNCH_CANCELLED", (cancelledAuto as HomeTargetLaunchOutcome.Failure).code)

        // Plan cancelled during manual existence check -> NEVER invokes startComponent or auto fallback
        var manualCancelledMidFlight = false
        var autoResolveCalls = 0
        val cancelledManual = HomeTargetCore.executeHomeTargetLaunchPlan(
            preferredComponentName = "com.custom.clock/.Main",
            isHostEligible = { true },
            isCancelled = { manualCancelledMidFlight },
            checkComponentExists = {
                manualCancelledMidFlight = true
                ComponentExistenceCheckOutcome.Exists
            },
            resolveAutoTarget = {
                autoResolveCalls += 1
                AutoTargetResolution(null, 0)
            },
            startComponent = { comp ->
                launched.add(comp)
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(0, autoResolveCalls)
        assertTrue(launched.isEmpty())
        assertTrue(cancelledManual is HomeTargetLaunchOutcome.Failure)
        assertEquals("LAUNCH_CANCELLED", (cancelledManual as HomeTargetLaunchOutcome.Failure).code)
    }

    @Test
    fun runOnMainThreadCancellably_timeoutOrInterruptBeforeStartRemovesCallbackAndNeverExecutes() {
        // 1. Timeout before posted runnable starts -> removes callback, returns LAUNCH_CANCELLED,
        //    and even if the runnable was already dequeued and runs later, execute is NEVER invoked
        val postedRef = AtomicReference<Runnable?>()
        val removedRef = AtomicReference<Runnable?>()
        val executeCount = AtomicInteger(0)

        val timedOut = HomeTargetCore.runOnMainThreadCancellably(
            isMainThread = { false },
            postAction = { runnable ->
                postedRef.set(runnable)
                true
            },
            removeAction = { runnable ->
                removedRef.set(runnable)
            },
            timeoutMs = 20L,
            execute = {
                executeCount.incrementAndGet()
                ComponentLaunchOutcome.Success
            },
        )
        assertTrue(timedOut is ComponentLaunchOutcome.Failure)
        assertEquals("LAUNCH_CANCELLED", (timedOut as ComponentLaunchOutcome.Failure).code)
        assertSame(postedRef.get(), removedRef.get())

        // Simulate Looper executing a runnable that was already dequeued right before removeCallbacks
        postedRef.get()!!.run()
        assertEquals(0, executeCount.get())

        // 2. InterruptedException before posted runnable starts -> removes callback, returns LAUNCH_CANCELLED,
        //    restores interrupt flag, and never invokes execute even if runnable runs later
        val postedInterruptRef = AtomicReference<Runnable?>()
        val removedInterruptRef = AtomicReference<Runnable?>()
        val interruptExecuteCount = AtomicInteger(0)
        val postedLatch = CountDownLatch(1)
        val resultRef = AtomicReference<ComponentLaunchOutcome?>()
        val interruptedAfterReturn = AtomicBoolean(false)

        val worker = Thread {
            val outcome = HomeTargetCore.runOnMainThreadCancellably(
                isMainThread = { false },
                postAction = { runnable ->
                    postedInterruptRef.set(runnable)
                    postedLatch.countDown()
                    true
                },
                removeAction = { runnable ->
                    removedInterruptRef.set(runnable)
                },
                timeoutMs = 5_000L,
                execute = {
                    interruptExecuteCount.incrementAndGet()
                    ComponentLaunchOutcome.Success
                },
            )
            interruptedAfterReturn.set(Thread.currentThread().isInterrupted)
            resultRef.set(outcome)
        }
        worker.start()
        assertTrue(postedLatch.await(2, TimeUnit.SECONDS))
        worker.interrupt()
        worker.join(2_000L)
        assertFalse(worker.isAlive)

        val interruptedOutcome = resultRef.get()
        assertTrue(interruptedOutcome is ComponentLaunchOutcome.Failure)
        assertEquals("LAUNCH_CANCELLED", (interruptedOutcome as ComponentLaunchOutcome.Failure).code)
        assertTrue(interruptedAfterReturn.get())
        assertSame(postedInterruptRef.get(), removedInterruptRef.get())

        postedInterruptRef.get()!!.run()
        assertEquals(0, interruptExecuteCount.get())
    }

    @Test
    fun runOnMainThreadCancellably_timeoutOrInterruptAfterStartWaitsForActualOutcomeWithoutContradiction() {
        // 1. Timeout expires while main thread has ALREADY started execute() ->
        //    must NOT remove callback or return LAUNCH_CANCELLED; waits and returns actual Success
        val startedLatch = CountDownLatch(1)
        val releaseExecuteLatch = CountDownLatch(1)
        val removeCalled = AtomicBoolean(false)
        val executeCount = AtomicInteger(0)
        val mainThreads = mutableListOf<Thread>()

        val outcomeRef = AtomicReference<ComponentLaunchOutcome?>()
        val worker = Thread {
            outcomeRef.set(
                HomeTargetCore.runOnMainThreadCancellably(
                    isMainThread = { false },
                    postAction = { runnable ->
                        val t = Thread(runnable, "fake-main-timeout")
                        mainThreads.add(t)
                        t.start()
                        true
                    },
                    removeAction = { removeCalled.set(true) },
                    timeoutMs = 30L,
                    execute = {
                        executeCount.incrementAndGet()
                        startedLatch.countDown()
                        assertTrue(releaseExecuteLatch.await(2, TimeUnit.SECONDS))
                        ComponentLaunchOutcome.Success
                    },
                ),
            )
        }
        worker.start()
        assertTrue(startedLatch.await(2, TimeUnit.SECONDS))
        // Let worker's 30ms await timeout elapse while execute() is still running
        Thread.sleep(80L)
        releaseExecuteLatch.countDown()
        worker.join(2_000L)
        mainThreads.forEach { it.join(2_000L) }

        assertEquals(1, executeCount.get())
        assertFalse(removeCalled.get())
        assertEquals(ComponentLaunchOutcome.Success, outcomeRef.get())

        // 2. InterruptedException while main thread has ALREADY started execute() returning APP_NOT_FOUND ->
        //    must NOT return LAUNCH_CANCELLED; waits for actual APP_NOT_FOUND and preserves interrupt flag
        val startedLatch2 = CountDownLatch(1)
        val releaseExecuteLatch2 = CountDownLatch(1)
        val removeCalled2 = AtomicBoolean(false)
        val outcomeRef2 = AtomicReference<ComponentLaunchOutcome?>()
        val interruptedAfterReturn2 = AtomicBoolean(false)
        val mainThreads2 = mutableListOf<Thread>()

        val worker2 = Thread {
            val outcome = HomeTargetCore.runOnMainThreadCancellably(
                isMainThread = { false },
                postAction = { runnable ->
                    val t = Thread(runnable, "fake-main-interrupt")
                    mainThreads2.add(t)
                    t.start()
                    true
                },
                removeAction = { removeCalled2.set(true) },
                timeoutMs = 5_000L,
                execute = {
                    startedLatch2.countDown()
                    assertTrue(releaseExecuteLatch2.await(2, TimeUnit.SECONDS))
                    ComponentLaunchOutcome.Failure("APP_NOT_FOUND", "Gone", "ActivityNotFoundException")
                },
            )
            interruptedAfterReturn2.set(Thread.currentThread().isInterrupted)
            outcomeRef2.set(outcome)
        }
        worker2.start()
        assertTrue(startedLatch2.await(2, TimeUnit.SECONDS))
        worker2.interrupt()
        Thread.sleep(40L)
        releaseExecuteLatch2.countDown()
        worker2.join(2_000L)
        mainThreads2.forEach { it.join(2_000L) }

        assertFalse(removeCalled2.get())
        assertTrue(interruptedAfterReturn2.get())
        val actualFailure = outcomeRef2.get()
        assertTrue(actualFailure is ComponentLaunchOutcome.Failure)
        assertEquals("APP_NOT_FOUND", (actualFailure as ComponentLaunchOutcome.Failure).code)
    }

    @Test
    fun runOnMainThreadCancellably_handlesPostFailureAndDirectMainThreadFastPath() {
        val executeCount = AtomicInteger(0)
        val postFailed = HomeTargetCore.runOnMainThreadCancellably(
            isMainThread = { false },
            postAction = { false },
            removeAction = {},
            timeoutMs = 100L,
            execute = {
                executeCount.incrementAndGet()
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(0, executeCount.get())
        assertTrue(postFailed is ComponentLaunchOutcome.Failure)
        assertEquals("ACTIVITY_NOT_FOREGROUND", (postFailed as ComponentLaunchOutcome.Failure).code)

        val direct = HomeTargetCore.runOnMainThreadCancellably(
            isMainThread = { true },
            postAction = { throw AssertionError("postAction must not be called on main thread") },
            removeAction = {},
            timeoutMs = 100L,
            execute = {
                executeCount.incrementAndGet()
                ComponentLaunchOutcome.Success
            },
        )
        assertEquals(1, executeCount.get())
        assertEquals(ComponentLaunchOutcome.Success, direct)
    }
}
