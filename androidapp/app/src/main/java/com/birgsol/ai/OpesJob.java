package com.birgsol.ai;

import android.app.job.JobParameters;
import android.app.job.JobService;

/* הבדיקה התקופתית של Opes (כל ~15 דקות, רק כשיש אינטרנט) */
public class OpesJob extends JobService {
    @Override public boolean onStartJob(final JobParameters p) { new Thread(() -> { try { OpesSync.peek(OpesJob.this); } finally { jobFinished(p, false); } }).start(); return true; }
    @Override public boolean onStopJob(JobParameters p) { return false; }
}
