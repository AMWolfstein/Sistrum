package com.amwolfstein.sistrum.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {
    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun checksOnceAndPersistsBeforeShowingEvenWhenDismissed() =
        runTest {
            val store = Notices()
            var requests = 0
            val checker =
                checker(store) {
                    requests++
                    "android-v2.0.0"
                }
            val model = AppUpdateViewModel(checker, "1.0.0") { throw AssertionError(it) }
            model.checkOnce()
            model.checkOnce()
            advanceUntilIdle()
            assertTrue(store.shown.contains(model.update.value!!.version))
            assertEquals(
                "the notice opens the release page for manual download",
                "https://github.com/release",
                model.update.value!!.releaseUrl,
            )
            model.dismiss()
            model.checkOnce()
            advanceUntilIdle()
            assertNull(model.update.value)
            assertEquals(1, requests)
            val reopened = AppUpdateViewModel(checker, "1.0.0") { throw AssertionError(it) }
            reopened.checkOnce()
            advanceUntilIdle()
            assertNull(reopened.update.value)
        }

    @Test fun errorsDoNotShowDialogAndNextLaunchCanRetry() =
        runTest {
            val store = Notices()
            var failures = 0
            val broken = AppUpdateViewModel(checker(store) { error("offline") }, "1.0.0") { failures++ }
            broken.checkOnce()
            advanceUntilIdle()
            assertNull(broken.update.value)
            assertTrue(store.shown.isEmpty())
            assertEquals(1, failures)
            val retry = AppUpdateViewModel(checker(store), "1.0.0") { throw AssertionError(it) }
            retry.checkOnce()
            advanceUntilIdle()
            assertNotNull(retry.update.value)
        }

    @Test fun D_APP_19_D_08_U_SET_19_the_update_notice_opens_the_release_page_for_manual_download() =
        runTest {
            val model = AppUpdateViewModel(checker(Notices()), "1.0.0") { throw AssertionError(it) }
            model.checkOnce()
            advanceUntilIdle()
            val update = model.update.value!!
            assertEquals("2.0.0", update.version)
            assertEquals("https://github.com/release", update.releaseUrl)
            model.dismiss()
            assertNull(model.update.value)
        }

    @Test fun D_APP_19_U_SET_19_manual_check_shows_an_already_noticed_release() =
        runTest {
            val store = Notices().apply { shown += "2.0.0" }
            val model = AppUpdateViewModel(checker(store), "1.0.0") { throw AssertionError(it) }
            model.checkNow()
            advanceUntilIdle()
            assertEquals("2.0.0", model.update.value?.version)
        }

    @Test fun persistenceFailureSkipsDialogAndCancellationIsNotLogged() =
        runTest {
            val store = Notices().apply { failSave = true }
            var failures = 0
            val model = AppUpdateViewModel(checker(store), "1.0.0") { failures++ }
            model.checkOnce()
            advanceUntilIdle()
            assertNull(model.update.value)
            assertTrue(store.shown.isEmpty())
            val cancelled = AppUpdateViewModel(checker(store) { throw CancellationException() }, "1.0.0") { failures++ }
            cancelled.checkOnce()
            advanceUntilIdle()
            assertEquals(1, failures)
        }

    private fun checker(
        store: Notices,
        tag: suspend () -> String = { "android-v2.0.0" },
    ) = CheckForAppUpdate(
        object : AppReleaseSource {
            override suspend fun latestTag() = tag()

            override suspend fun publishedRelease(tag: String) = AppUpdate("2.0.0", "Notes", "https://github.com/release")
        },
        store,
        ReleaseChannel.Android,
    )

    private class Notices : UpdateNoticeStore {
        val shown = mutableSetOf<String>()
        var failSave = false

        override suspend fun wasShown(version: String) = version in shown

        override suspend fun markShown(version: String): Boolean {
            if (failSave) error("disk full")
            return shown.add(version)
        }
    }
}
