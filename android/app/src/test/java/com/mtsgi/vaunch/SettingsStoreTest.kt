package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private class InMemorySettingsBackend(
    private val onWrite: ((key: String, value: String) -> Boolean)? = null,
    private val onRead: ((key: String) -> String?)? = null,
) : SettingsKeyValueBackend {
    private val map = mutableMapOf<String, String>()

    override fun getString(key: String): String? {
        onRead?.let { return it(key) }
        return map[key]
    }

    override fun putStringCommit(key: String, value: String): Boolean {
        val allowed = onWrite?.invoke(key, value) ?: true
        if (!allowed) {
            return false
        }
        map[key] = value
        return true
    }
}

class SettingsStoreTest {
    @Test
    fun loadAndSave_persistsRawJsonAndReturnsUtf8ByteLength() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val store = SettingsStore(InMemorySettingsBackend(), executor)
            assertNull(store.loadRawSync())

            val payload = """{"schemaVersion":1,"home":{"favorites":[{"componentName":"a/.B","label":"日本語"}],"favoritesAlign":"bottom"}}"""
            val bytes = store.saveRawSync(payload)
            assertEquals(payload.toByteArray(Charsets.UTF_8).size, bytes)
            assertEquals(payload, store.loadRawSync())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun saveRawSync_rejectsBlankAndOversizedPayloadsWithoutOverwriting() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val store = SettingsStore(InMemorySettingsBackend(), executor)
            val initial = """{"schemaVersion":1,"home":{"favorites":[],"favoritesAlign":"top"}}"""
            store.saveRawSync(initial)

            try {
                store.saveRawSync("   ")
                fail("Expected IllegalArgumentException for blank payload")
            } catch (_: IllegalArgumentException) {
                // expected
            }

            val oversized = "a".repeat(SettingsStore.MAX_SETTINGS_BYTES + 1)
            try {
                store.saveRawSync(oversized)
                fail("Expected IllegalArgumentException for oversized payload")
            } catch (_: IllegalArgumentException) {
                // expected
            }

            assertEquals(initial, store.loadRawSync())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun saveRawSync_throwsSettingsWriteExceptionWhenCommitReturnsFalse() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val store = SettingsStore(
                InMemorySettingsBackend(onWrite = { _, _ -> false }),
                executor,
            )
            try {
                store.saveRawSync("""{"schemaVersion":1}""")
                fail("Expected SettingsWriteException when commit returns false")
            } catch (_: SettingsWriteException) {
                // expected
            }
            assertNull(store.loadRawSync())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun asyncOperations_executeInStrictFifoOrderAndReportReadErrors() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val observedWrites = CopyOnWriteArrayList<String>()
            val backend = InMemorySettingsBackend(
                onWrite = { _, value ->
                    observedWrites.add(value)
                    true
                },
            )
            val store = SettingsStore(backend, executor)
            val latch = CountDownLatch(4)
            val loadedAfterWrites = AtomicReference<String?>()

            store.saveRawAsync("""{"seq":1}""", { latch.countDown() }, { fail("Unexpected error: $it") })
            store.saveRawAsync("""{"seq":2}""", { latch.countDown() }, { fail("Unexpected error: $it") })
            store.saveRawAsync("""{"seq":3}""", { latch.countDown() }, { fail("Unexpected error: $it") })
            store.loadRawAsync(
                onSuccess = { raw ->
                    loadedAfterWrites.set(raw)
                    latch.countDown()
                },
                onError = { fail("Unexpected load error: $it") },
            )

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("""{"seq":1}""", """{"seq":2}""", """{"seq":3}"""), observedWrites)
            assertEquals("""{"seq":3}""", loadedAfterWrites.get())

            val failingBackend = InMemorySettingsBackend(
                onRead = { throw IllegalStateException("disk read error") },
            )
            val failingStore = SettingsStore(failingBackend, executor)
            val errorLatch = CountDownLatch(1)
            val caught = AtomicReference<Throwable?>()
            failingStore.loadRawAsync(
                onSuccess = { fail("Expected read error") },
                onError = { err ->
                    caught.set(err)
                    errorLatch.countDown()
                },
            )
            assertTrue(errorLatch.await(5, TimeUnit.SECONDS))
            assertTrue(caught.get() is IllegalStateException)
        } finally {
            executor.shutdownNow()
        }
    }
}
