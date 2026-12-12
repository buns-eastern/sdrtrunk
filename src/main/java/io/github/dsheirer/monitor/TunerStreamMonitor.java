/*
 * *****************************************************************************
 * Copyright (C) 2014-2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 * ****************************************************************************
 */

package io.github.dsheirer.monitor;

import io.github.dsheirer.dsp.filter.channelizer.PolyphaseChannelManager;
import io.github.dsheirer.dsp.filter.channelizer.PolyphaseChannelSource;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.TunerController;
import io.github.dsheirer.source.tuner.manager.ChannelSourceManager;
import io.github.dsheirer.source.tuner.manager.DiscoveredTuner;
import io.github.dsheirer.source.tuner.manager.PolyphaseChannelSourceManager;
import io.github.dsheirer.source.tuner.manager.TunerManager;
import io.github.dsheirer.util.Dispatcher;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Watches the sample stream of every tuner and reports where a stream stops.  Every 50 ms, on a separate thread, it
 * also asks each tuner controller to check its own stream (see TunerController.checkStreamHealth), which lets a tuner restart a stream that
 * its library stopped on its own.  The monitor itself changes nothing.
 *
 * A tuner's samples pass three hand-offs on their way to a channel:
 *   1. the tuner (and its library) delivering buffers to SDRTrunk
 *   2. the channelizer taking those buffers from its queue
 *   3. each channel receiving its share of the samples
 *
 * Every second, each hand-off is checked.  When one that should be flowing has passed nothing for 3 seconds, an
 * ERROR naming the hand-off that stopped first is logged along with every detail available (including the tuner
 * library's own view of its stream), and a snapshot of every thread is saved to the log folder.  A second snapshot is
 * saved if the stream is still stopped SECOND_SNAPSHOT_SECONDS later, and recovery is logged.  Once a minute a one-line
 * summary per tuner records the flow through each hand-off, so the log shows what led up to a stop.
 *
 * Runs on its own daemon thread so that a stuck shared thread pool can't stop it.  Never throws.
 */
public class TunerStreamMonitor
{
    private static final Logger mLog = LoggerFactory.getLogger(TunerStreamMonitor.class);
    private static final long CHECK_INTERVAL_MS = 1_000;
    private static final long HEALTH_CHECK_INTERVAL_MS = 50;
    private static final long DEFAULT_STALL_SECONDS = 3;
    private static final long DEFAULT_GRACE_SECONDS = 6;
    private static final long SECOND_SNAPSHOT_SECONDS = 30;
    private static final long SUMMARY_INTERVAL_MS = 60_000;
    private static final int MAX_SNAPSHOT_FILES = 12;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final Supplier<List<DiscoveredTuner>> mTunerSupplier;
    private final long mStallSeconds;
    private final long mGraceSeconds;
    private final Map<TunerController,TunerWatch> mWatches = new IdentityHashMap<>();
    private volatile boolean mRunning;
    private long mLastSummary = System.currentTimeMillis();
    private int mSnapshotFiles = 0;

    /**
     * Constructs an instance
     * @param tunerManager providing the discovered tuners
     */
    public TunerStreamMonitor(TunerManager tunerManager)
    {
        this(tunerManager != null ? () -> tunerManager.getDiscoveredTunerModel().getDiscoveredTuners() : null,
            DEFAULT_STALL_SECONDS, DEFAULT_GRACE_SECONDS);
    }

    /**
     * Constructs an instance with a tuner supplier and timings, for testing.
     * @param tunerSupplier providing the discovered tuners
     * @param stallSeconds without samples before a hand-off is reported as stopped
     * @param graceSeconds after a stream or channel starts before it is checked
     */
    TunerStreamMonitor(Supplier<List<DiscoveredTuner>> tunerSupplier, long stallSeconds, long graceSeconds)
    {
        mTunerSupplier = tunerSupplier;
        mStallSeconds = stallSeconds;
        mGraceSeconds = graceSeconds;
    }

    /**
     * Starts watching.
     */
    public synchronized void start()
    {
        if(mRunning || mTunerSupplier == null)
        {
            return;
        }

        mRunning = true;
        Thread thread = new Thread(this::run, "sdrtrunk tuner stream monitor");
        thread.setDaemon(true);
        thread.start();
        Thread healthThread = new Thread(this::runHealthChecks, "sdrtrunk tuner stream health check");
        healthThread.setDaemon(true);
        healthThread.start();
        mLog.info("Tuner stream monitor started - watching tuner, channelizer and channel sample flow");
    }

    /**
     * Stops watching.
     */
    public void stop()
    {
        mRunning = false;
    }

    private void run()
    {
        while(mRunning)
        {
            try
            {
                Thread.sleep(CHECK_INTERVAL_MS);
                check();
            }
            catch(InterruptedException ie)
            {
                return;
            }
            catch(Throwable t)
            {
                mLog.error("Tuner stream monitor check failed (continuing)", t);
            }
        }
    }

    /**
     * Asks each tuner to check its own sample stream every HEALTH_CHECK_INTERVAL_MS, on its own thread, so that a
     * tuner whose library stopped its stream is restarted quickly (see TunerController.checkStreamHealth).  The check
     * is cheap: it never waits for a tuner lock and only asks the tuner library for its streaming state.
     */
    private void runHealthChecks()
    {
        while(mRunning)
        {
            try
            {
                Thread.sleep(HEALTH_CHECK_INTERVAL_MS);

                for(DiscoveredTuner discoveredTuner : mTunerSupplier.get())
                {
                    if(discoveredTuner.hasTuner() && discoveredTuner.getTuner().getTunerController() != null)
                    {
                        try
                        {
                            discoveredTuner.getTuner().getTunerController().checkStreamHealth();
                        }
                        catch(Throwable t)
                        {
                            mLog.error("Tuner stream health check failed for [" +
                                discoveredTuner.getTuner().getPreferredName() + "] (continuing)", t);
                        }
                    }
                }
            }
            catch(InterruptedException ie)
            {
                return;
            }
            catch(Throwable t)
            {
                mLog.error("Tuner stream health check failed (continuing)", t);
            }
        }
    }

    synchronized void check()
    {
        long now = System.nanoTime();
        boolean summaryDue = System.currentTimeMillis() - mLastSummary >= SUMMARY_INTERVAL_MS;

        if(summaryDue)
        {
            mLastSummary = System.currentTimeMillis();
        }

        Map<TunerController,TunerWatch> seen = new IdentityHashMap<>();

        for(DiscoveredTuner discoveredTuner : mTunerSupplier.get())
        {
            if(!discoveredTuner.hasTuner())
            {
                continue;
            }

            Tuner tuner = discoveredTuner.getTuner();
            TunerController controller = tuner.getTunerController();

            if(controller == null)
            {
                continue;
            }

            TunerWatch watch = mWatches.get(controller);

            if(watch == null)
            {
                watch = new TunerWatch(tuner.getPreferredName(), now);
            }

            seen.put(controller, watch);
            watch.check(tuner, controller, now, summaryDue);
        }

        mWatches.clear();
        mWatches.putAll(seen);
    }

    /**
     * Where the named tuner's stream is currently stopped, or null if it is flowing, for testing.
     */
    synchronized String getStalledAt(String tunerName)
    {
        for(TunerWatch watch : mWatches.values())
        {
            if(watch.mName.equals(tunerName))
            {
                return watch.mStalledAt;
            }
        }

        return null;
    }

    /**
     * Saves the report and a snapshot of every thread to the log folder.
     */
    private void saveSnapshot(String report)
    {
        Path directory = StallWatch.logDirectory();

        if(directory == null || mSnapshotFiles >= MAX_SNAPSHOT_FILES)
        {
            return;
        }

        mSnapshotFiles++;
        String stamp = LocalDateTime.now().format(FILE_TIME);

        try
        {
            Path file = directory.resolve(stamp + "_sdrtrunk_tuner_stream_stopped.log");
            Files.writeString(file, "sdrtrunk tuner stream stopped " + LocalDateTime.now() + "\n\n" + report +
                "\n\n" + StallWatch.threadReport(), StandardCharsets.UTF_8);
            mLog.error("Tuner stream report and thread snapshot saved to " + file);
        }
        catch(Throwable t)
        {
            mLog.error("Unable to save tuner stream report: " + t.getMessage());
        }

        try
        {
            Path allFile = directory.resolve(stamp + "_sdrtrunk_tuner_stream_stopped_all_threads.log").toAbsolutePath();

            if(!Files.exists(allFile))
            {
                ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
                    .dumpThreads(allFile.toString(), HotSpotDiagnosticMXBean.ThreadDumpFormat.TEXT_PLAIN);
            }
        }
        catch(Throwable t)
        {
            mLog.error("Unable to save the full thread snapshot: " + t.getMessage());
        }
    }

    private static long ageSeconds(long nowNanos, long thenNanos)
    {
        return (nowNanos - thenNanos) / NANOS_PER_SECOND;
    }

    private static String ms(long value)
    {
        return value < 0 ? "never" : value + " ms ago";
    }

    /**
     * Watch state for one tuner.
     */
    private class TunerWatch
    {
        private final String mName;
        private final long mFirstSeenNanos;
        private long mListenersSinceNanos;
        private long mPipelineSinceNanos;
        private final Map<PolyphaseChannelSource,Long> mChannelFirstSeen = new IdentityHashMap<>();
        private String mStalledAt;
        private long mStalledSinceNanos;
        private boolean mSecondSnapshotTaken;
        private long mSummaryTunerBuffers;
        private long mSummaryChannelizerBuffers;

        TunerWatch(String name, long now)
        {
            mName = name;
            mFirstSeenNanos = now;
        }

        void check(Tuner tuner, TunerController controller, long now, boolean summaryDue)
        {
            StreamCounter tunerCounter = controller.getTunerOutputCounter();
            boolean hasListeners = controller.hasBufferListenersUnlocked();

            if(hasListeners)
            {
                if(mListenersSinceNanos == 0)
                {
                    mListenersSinceNanos = now;
                }
            }
            else
            {
                mListenersSinceNanos = 0;
            }

            PolyphaseChannelManager channelManager = null;
            ChannelSourceManager sourceManager = tuner.getChannelSourceManager();

            if(sourceManager instanceof PolyphaseChannelSourceManager pcsm)
            {
                channelManager = pcsm.getPolyphaseChannelManager();
            }

            boolean pipelineRunning = channelManager != null && channelManager.isPipelineRunningForDiagnostics();

            if(pipelineRunning)
            {
                if(mPipelineSinceNanos == 0)
                {
                    mPipelineSinceNanos = now;
                }
            }
            else
            {
                mPipelineSinceNanos = 0;
            }

            List<PolyphaseChannelSource> sources = channelManager != null ?
                channelManager.getChannelSourcesForDiagnostics() : List.of();

            //Track when each channel was first seen, forgetting channels that have closed
            Map<PolyphaseChannelSource,Long> current = new IdentityHashMap<>();

            for(PolyphaseChannelSource source : sources)
            {
                Long first = mChannelFirstSeen.get(source);
                current.put(source, first != null ? first : now);
            }

            mChannelFirstSeen.clear();
            mChannelFirstSeen.putAll(current);

            //Find the first hand-off that should be flowing but has passed nothing for the stall time
            String stalledAt = null;

            long tunerAge = tunerCounter.getLastNanos() == 0 ? Long.MAX_VALUE : ageSeconds(now, tunerCounter.getLastNanos());

            if(hasListeners && ageSeconds(now, mListenersSinceNanos) >= mGraceSeconds && tunerAge >= mStallSeconds)
            {
                stalledAt = "hand-off 1 (tuner -> SDRTrunk): the tuner has delivered no samples for " +
                    (tunerAge == Long.MAX_VALUE ? "its whole run" : tunerAge + " s");
            }
            else if(pipelineRunning && channelManager != null && tunerAge < mStallSeconds &&
                ageSeconds(now, mPipelineSinceNanos) >= mGraceSeconds)
            {
                StreamCounter channelizerCounter = channelManager.getChannelizerInputCounter();
                long channelizerAge = channelizerCounter.getLastNanos() == 0 ? Long.MAX_VALUE :
                    ageSeconds(now, channelizerCounter.getLastNanos());

                if(channelizerAge >= mStallSeconds)
                {
                    stalledAt = "hand-off 2 (tuner -> channelizer): the tuner is delivering but the channelizer has " +
                        "taken nothing for " + (channelizerAge == Long.MAX_VALUE ? "its whole run" : channelizerAge + " s");
                }
                else
                {
                    StringBuilder stalledChannels = new StringBuilder();

                    for(Map.Entry<PolyphaseChannelSource,Long> entry : mChannelFirstSeen.entrySet())
                    {
                        if(ageSeconds(now, entry.getValue()) < mGraceSeconds)
                        {
                            continue;
                        }

                        StreamCounter channelCounter = entry.getKey().getChannelOutputCounter();
                        long channelAge = channelCounter.getLastNanos() == 0 ? Long.MAX_VALUE :
                            ageSeconds(now, channelCounter.getLastNanos());

                        if(channelAge >= mStallSeconds)
                        {
                            stalledChannels.append(" ").append(entry.getKey().getTunerChannel().getFrequency());
                        }
                    }

                    if(!stalledChannels.isEmpty())
                    {
                        stalledAt = "hand-off 3 (channelizer -> channel): the channelizer is running but these " +
                            "channels have received nothing for " + mStallSeconds + "+ s:" + stalledChannels;
                    }
                }
            }

            if(stalledAt != null)
            {
                if(mStalledAt == null)
                {
                    mStalledAt = stalledAt;
                    mStalledSinceNanos = now;
                    mSecondSnapshotTaken = false;
                    String report = report(tuner, controller, channelManager, sources, now, false);
                    mLog.error("TUNER STREAM STOPPED - [" + mName + "] at " + stalledAt + "\n" + report);
                    saveSnapshot("TUNER STREAM STOPPED - [" + mName + "] at " + stalledAt + "\n" + report);
                }
                else if(!mSecondSnapshotTaken && ageSeconds(now, mStalledSinceNanos) >= SECOND_SNAPSHOT_SECONDS)
                {
                    mSecondSnapshotTaken = true;
                    String report = report(tuner, controller, channelManager, sources, now, false);
                    mLog.error("TUNER STREAM STILL STOPPED after " + ageSeconds(now, mStalledSinceNanos) + " s - [" +
                        mName + "] at " + stalledAt + "\n" + report);
                    saveSnapshot("TUNER STREAM STILL STOPPED after " + ageSeconds(now, mStalledSinceNanos) +
                        " s - [" + mName + "] at " + stalledAt + "\n" + report);
                }
            }
            else if(mStalledAt != null)
            {
                mLog.warn("TUNER STREAM RESUMED - [" + mName + "] after " + ageSeconds(now, mStalledSinceNanos) +
                    " s stopped at " + mStalledAt);
                mStalledAt = null;
            }

            if(summaryDue)
            {
                summary(tuner, controller, channelManager, sources, now);
            }
        }

        /**
         * Everything known about this tuner's sample stream.
         */
        private String report(Tuner tuner, TunerController controller, PolyphaseChannelManager channelManager,
                              List<PolyphaseChannelSource> sources, long now, boolean resetPeriod)
        {
            StringBuilder sb = new StringBuilder();
            StreamCounter tunerCounter = controller.getTunerOutputCounter();
            sb.append("  Tuner [").append(mName).append("] ").append(tuner.getClass().getSimpleName());
            sb.append(" frequency ").append(controller.getFrequency());
            sb.append(" sample rate ").append((long)controller.getSampleRate());
            sb.append(" | watched ").append(ageSeconds(now, mFirstSeenNanos)).append(" s");
            sb.append(" | buffer listeners ").append(controller.hasBufferListenersUnlocked()).append("\n");
            sb.append("  Hand-off 1 tuner -> SDRTrunk: ").append(tunerCounter.getBuffers()).append(" buffers, ")
                .append(tunerCounter.getSamples()).append(" samples, last ")
                .append(ms(tunerCounter.getMillisecondsSinceLast(now))).append("\n");

            String tunerDetails = controller.getStreamDiagnostics(resetPeriod);

            if(tunerDetails != null)
            {
                sb.append("  Tuner library: ").append(tunerDetails).append("\n");
            }

            if(channelManager != null)
            {
                StreamCounter channelizerCounter = channelManager.getChannelizerInputCounter();
                Dispatcher<?> dispatcher = channelManager.getBufferDispatcherForDiagnostics();
                sb.append("  Hand-off 2 tuner -> channelizer: ").append(channelizerCounter.getBuffers())
                    .append(" buffers, last ").append(ms(channelizerCounter.getMillisecondsSinceLast(now)))
                    .append(" | pipeline running ").append(channelManager.isPipelineRunningForDiagnostics())
                    .append(" | queue running ").append(dispatcher.isRunning())
                    .append(", queued ").append(dispatcher.getQueueSize()).append(" buffers / ")
                    .append(dispatcher.getQueuedWeight()).append(" samples, dropped ")
                    .append(dispatcher.getDroppedCount()).append("\n");
                sb.append("  Hand-off 3 channelizer -> channels: ").append(sources.size()).append(" channels\n");

                for(PolyphaseChannelSource source : sources)
                {
                    StreamCounter channelCounter = source.getChannelOutputCounter();
                    sb.append("    ").append(source.getTunerChannel().getFrequency()).append(": ")
                        .append(channelCounter.getBuffers()).append(" buffers, last ")
                        .append(ms(channelCounter.getMillisecondsSinceLast(now))).append(", open ")
                        .append(ageSeconds(now, channelCounter.getCreatedNanos())).append(" s\n");
                }
            }
            else
            {
                sb.append("  No polyphase channelizer for this tuner\n");
            }

            return sb.toString();
        }

        /**
         * One line per tuner per minute with the flow through each hand-off.
         */
        private void summary(Tuner tuner, TunerController controller, PolyphaseChannelManager channelManager,
                             List<PolyphaseChannelSource> sources, long now)
        {
            long tunerBuffers = controller.getTunerOutputCounter().getBuffers();
            long channelizerBuffers = channelManager != null ? channelManager.getChannelizerInputCounter().getBuffers() : 0;
            int quietChannels = 0;

            for(PolyphaseChannelSource source : sources)
            {
                long last = source.getChannelOutputCounter().getMillisecondsSinceLast(now);

                if(last < 0 || last >= mStallSeconds * 1000)
                {
                    quietChannels++;
                }
            }

            StringBuilder sb = new StringBuilder();
            sb.append("Tuner stream [").append(mName).append("] last minute: tuner ")
                .append(tunerBuffers - mSummaryTunerBuffers).append(" buffers");

            if(channelManager != null)
            {
                Dispatcher<?> dispatcher = channelManager.getBufferDispatcherForDiagnostics();
                sb.append(" | channelizer ").append(channelizerBuffers - mSummaryChannelizerBuffers)
                    .append(" buffers, queued ").append(dispatcher.getQueueSize())
                    .append(", queue dropped ").append(dispatcher.getDroppedCount());
                sb.append(" | ").append(sources.size()).append(" channels, ").append(quietChannels)
                    .append(" with no samples in the last ").append(mStallSeconds).append(" s");
            }

            String tunerDetails = controller.getStreamDiagnostics(true);

            if(tunerDetails != null)
            {
                sb.append(" | ").append(tunerDetails);
            }

            mLog.info(sb.toString());
            mSummaryTunerBuffers = tunerBuffers;
            mSummaryChannelizerBuffers = channelizerBuffers;
        }
    }
}
