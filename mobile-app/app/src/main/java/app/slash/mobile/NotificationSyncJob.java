package app.slash.mobile;

import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.concurrent.Future;

/** Network-constrained catch-up only. The backend, not the job, executes tasks. */
public final class NotificationSyncJob extends JobService {
    private Future<?> work;

    @Override public boolean onStartJob(JobParameters params) {
        work = TaskAlerts.NETWORK.submit(() -> {
            try { TaskAlerts.sync(this); }
            catch (Exception ignored) { /* next interval or app resume retries */ }
            finally { if (!Thread.currentThread().isInterrupted()) jobFinished(params, false); }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (work != null) work.cancel(true);
        return true;
    }
}
