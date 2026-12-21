package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.JobRestorePolicy
import com.shivrajtode.superflasher.core.JobStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class JobRestoreTest {
    @Test fun finishedJobsNeverRestorePopup() {
        assertEquals(JobRestorePolicy.Action.CLEAR, JobRestorePolicy.actionFor(JobStatus.SUCCESS))
        assertEquals(JobRestorePolicy.Action.CLEAR, JobRestorePolicy.actionFor(JobStatus.FAILED))
        assertEquals(JobRestorePolicy.Action.CLEAR, JobRestorePolicy.actionFor(JobStatus.CANCELLED))
        assertEquals(JobRestorePolicy.Action.CLEAR, JobRestorePolicy.actionFor(JobStatus.IDLE))
    }

    @Test fun runningJobShowsInterruptedOnce() {
        assertEquals(
            JobRestorePolicy.Action.SHOW_INTERRUPTED_ONCE,
            JobRestorePolicy.actionFor(JobStatus.RUNNING),
        )
    }
}
