package kr.frame.family;

import android.app.job.JobParameters;
import android.app.job.JobService;

public final class UpdateJob extends JobService {
    @Override public boolean onStartJob(JobParameters job) {
        AppUpdates.check(this,false,() -> jobFinished(job,false));
        return true;
    }
    @Override public boolean onStopJob(JobParameters job) { return true; }
}
