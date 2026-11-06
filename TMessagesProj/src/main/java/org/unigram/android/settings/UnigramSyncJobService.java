package org.unigram.android.settings;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;

public final class UnigramSyncJobService extends JobService {
    private static final int JOB_ID = 0x4e585359;
    private static boolean schedulingFailed;
    static boolean backgroundUnavailable() { return schedulingFailed; }
    private static void schedulingResult(boolean failed) {
        if (schedulingFailed == failed) return;
        schedulingFailed = failed;
        UnigramBotSync.backgroundScheduleChanged();
    }
    private JobParameters running;
    private UnigramBotSync.Operation botOperation;
    private boolean serverRunning;
    private long generation;

    static void update() {
        AndroidUtilities.runOnUIThread(UnigramSyncJobService::updateOnMain);
    }

    private static void updateOnMain() {
        Context context = ApplicationLoader.applicationContext;
        JobScheduler scheduler = (JobScheduler)context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) { schedulingResult(true); return; }
        boolean server = false, bot = false;
        long interval = 1440 * 60000L;
        for (int slot = 0; slot < UserConfig.MAX_ACCOUNT_COUNT; ++slot) {
            if (!UserConfig.getInstance(slot).isClientActivated()) continue;
            server |= UnigramServerSync.automaticWork(slot);
            if (UnigramBotSync.automaticEnabled(slot)) {
                bot = true;
                interval = Math.min(interval, UnigramBotSync.intervalMinutes(slot) * 60000L);
            }
        }
        if (!server && !bot) { scheduler.cancel(JOB_ID); schedulingResult(false); return; }
        if (server) interval = Math.min(interval, 15 * 60000L);
        JobInfo previous = null;
        for (JobInfo pending : scheduler.getAllPendingJobs()) if (pending.getId() == JOB_ID) previous = pending;
        boolean batteryNotLow = bot && !server;
        long flex = Math.max(5 * 60000L, interval / 2);
        if (previous != null && previous.getIntervalMillis() == interval
                && previous.isPersisted() == bot
                && (Build.VERSION.SDK_INT < 24 || previous.getFlexMillis() == flex)
                && (Build.VERSION.SDK_INT < 26 || previous.isRequireBatteryNotLow() == batteryNotLow)) { schedulingResult(false); return; }
        JobInfo.Builder builder = new JobInfo.Builder(JOB_ID, new ComponentName(context, UnigramSyncJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(bot);
        if (Build.VERSION.SDK_INT >= 24) builder.setPeriodic(interval, flex);
        else builder.setPeriodic(interval);
        if (Build.VERSION.SDK_INT >= 26) builder.setRequiresBatteryNotLow(batteryNotLow);
        boolean failure;
        try { failure = scheduler.schedule(builder.build()) != JobScheduler.RESULT_SUCCESS; }
        catch (RuntimeException unavailable) { failure = true; }
        schedulingResult(failure);
    }

    private boolean batteryAllowsBot() {
        PowerManager power = (PowerManager)getSystemService(Context.POWER_SERVICE);
        if (power != null && power.isPowerSaveMode()) return false;
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) return true;
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        return battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                || level < 0 || scale <= 0 || level * 100L > scale * 15L;
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        ApplicationLoader.postInitApplication();
        int slot = UserConfig.selectedAccount;
        if (!UserConfig.getInstance(slot).isClientActivated()) return false;
        boolean server = UnigramServerSync.automaticWork(slot);
        boolean bot = UnigramBotSync.automaticEnabled(slot) && System.currentTimeMillis() >= UnigramBotSync.nextCheck(slot)
                && batteryAllowsBot();
        if (!server && !bot) return false;
        running = parameters;
        long token = ++generation;
        AndroidUtilities.runOnUIThread(() -> {
            if (running != parameters || token != generation) return;
            if (bot) {
                botOperation = UnigramBotSync.checkAutomatic(slot, true, result -> {
                    if (running != parameters || token != generation) return;
                    botOperation = null;
                    runServer(slot, parameters, token);
                });
            } else runServer(slot, parameters, token);
        }, 1);
        return true;
    }

    private void runServer(int slot, JobParameters parameters, long token) {
        if (running != parameters || token != generation) return;
        if (UserConfig.selectedAccount != slot || !UserConfig.getInstance(slot).isClientActivated() || !UnigramServerSync.automaticWork(slot)) {
            running = null;
            jobFinished(parameters, false);
            return;
        }
        serverRunning = true;
        UnigramServerSync.synchronize(slot, false, false, result -> {
            if (running != parameters || token != generation) return;
            serverRunning = false;
            running = null;
            jobFinished(parameters, "unavailable".equals(result.message) || "busy".equals(result.message));
        });
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (running != parameters) return false;
        running = null;
        ++generation;
        if (botOperation != null) botOperation.cancel();
        botOperation = null;
        boolean retryServer = serverRunning;
        serverRunning = false;
        if (retryServer) UnigramServerSync.policyChanged();
        return retryServer;
    }
}
