package com.amwolfstein.sistrum.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class AppUpdateViewModel(
    private val checker: CheckForAppUpdate,
    private val installedVersion: String,
    private val logFailure: (Exception) -> Unit,
) : ViewModel() {
    private var autoStarted = false
    private var running = false
    private val pending = MutableStateFlow<AppUpdate?>(null)
    val update = pending.asStateFlow()

    /** Launch-time check, skipped when the user turned automatic checks off. */
    fun checkOnce() {
        if (autoStarted) return
        autoStarted = true
        launchCheck(showEvenIfAlreadyNoticed = false)
    }

    /** The explicit Settings action ignores the once-per-version notice marker. */
    fun checkNow() {
        launchCheck(showEvenIfAlreadyNoticed = true)
    }

    private fun launchCheck(showEvenIfAlreadyNoticed: Boolean) {
        if (running) return
        running = true
        viewModelScope.launch {
            try {
                val release =
                    if (showEvenIfAlreadyNoticed) {
                        checker.checkManually(installedVersion)
                    } else {
                        checker.check(installedVersion)
                    } ?: return@launch
                val markShown = checker.markShown(release)
                if (showEvenIfAlreadyNoticed || markShown) pending.value = release
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logFailure(error)
            } finally {
                running = false
            }
        }
    }

    fun dismiss() {
        pending.value = null
    }

    class Factory(
        private val checker: CheckForAppUpdate,
        private val installedVersion: String,
        private val logFailure: (Exception) -> Unit,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            check(modelClass.isAssignableFrom(AppUpdateViewModel::class.java))
            return AppUpdateViewModel(checker, installedVersion, logFailure) as T
        }
    }
}
