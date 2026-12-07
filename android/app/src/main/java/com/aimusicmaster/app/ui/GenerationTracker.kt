package com.aimusicmaster.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aimusicmaster.app.App
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.DraftBus
import com.aimusicmaster.app.data.JobDto
import com.aimusicmaster.app.work.JobWatchWorker
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class TrackedJob(val job: JobDto, val title: String)

/**
 * Activity-wide view of generation jobs. While the app is open it polls the backend every 1.5 s so the progress bar
 * shows the server's real stage; JobWatchWorker takes over in the background.
 */
class GenerationTracker(app: Application) : AndroidViewModel(app) {
    private val repo = App.instance.repo
    private val _jobs = MutableStateFlow<List<TrackedJob>>(emptyList())
    val jobs: StateFlow<List<TrackedJob>> = _jobs
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private var poller: Job? = null

    init {
        refreshActive()
    }

    fun refreshActive() = viewModelScope.launch {
        repo.activeJobs().onSuccess { list ->
            val known = _jobs.value.map { it.job.id }.toSet()
            val added = list.filter { it.id !in known }.map { TrackedJob(it, "") }
            if (added.isNotEmpty()) {
                _jobs.value = added + _jobs.value
                ensurePolling()
            }
        }
    }

    /** Starts a job through [start] and tracks it. */
    fun launch(title: String, start: suspend () -> Result<JobDto>) = viewModelScope.launch {
        start().onSuccess { job ->
            _jobs.value = listOf(TrackedJob(job, title)) + _jobs.value
            JobWatchWorker.enqueue(getApplication(), job.id, title)
            ensurePolling()
        }.onFailure { _error.value = (it as? ApiException)?.code ?: "unknown" }
    }

    fun cancel(jobId: String) = viewModelScope.launch {
        repo.cancelJob(jobId).onSuccess { update(it) }.onFailure { _error.value = (it as? ApiException)?.code }
        JobWatchWorker.cancel(getApplication(), jobId)
    }

    fun dismiss(jobId: String) {
        _jobs.value = _jobs.value.filterNot { it.job.id == jobId }
    }

    fun clearError() { _error.value = null }

    private fun update(job: JobDto) {
        _jobs.value = _jobs.value.map { if (it.job.id == job.id) it.copy(job = job) else it }
    }

    private fun ensurePolling() {
        if (poller?.isActive == true) return
        poller = viewModelScope.launch {
            while (_jobs.value.any { it.job.isActive }) {
                for (t in _jobs.value.filter { it.job.isActive }) {
                    repo.job(t.job.id).onSuccess { fresh ->
                        update(fresh)
                        if (fresh.status == "succeeded") {
                            repo.libraryChanged()
                            JobWatchWorker.cancel(getApplication(), fresh.id)
                        }
                    }
                }
                delay(1500)
            }
        }
    }

    override fun onCleared() {
        DraftBus.clear()
        super.onCleared()
    }
}
