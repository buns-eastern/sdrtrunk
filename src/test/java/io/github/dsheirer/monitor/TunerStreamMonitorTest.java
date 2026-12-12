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

import io.github.dsheirer.buffer.FloatNativeBuffer;
import io.github.dsheirer.buffer.INativeBuffer;
import io.github.dsheirer.dsp.filter.channelizer.PolyphaseChannelSource;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.sample.complex.ComplexSamples;
import io.github.dsheirer.source.tuner.LoggingTunerErrorListener;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.TunerType;
import io.github.dsheirer.source.tuner.channel.ChannelSpecification;
import io.github.dsheirer.source.tuner.channel.TunerChannel;
import io.github.dsheirer.source.tuner.channel.TunerChannelSource;
import io.github.dsheirer.settings.source.ChannelizerType;
import io.github.dsheirer.source.tuner.manager.DiscoveredTuner;
import io.github.dsheirer.source.tuner.test.TestTunerController;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that the tuner stream monitor reports where a sample stream stops, using a real polyphase channelizer fed by a
 * test tuner whose buffers are delivered by the test.
 */
public class TunerStreamMonitorTest
{
    private static final String NAME = "Monitor Test Tuner";
    private static final ChannelSpecification SPECIFICATION = new ChannelSpecification(25000.0, 12500, 6000.0, 7000.0);
    private static final int SAMPLES_PER_BUFFER = TestTunerController.SAMPLE_RATE / 20;

    private TunerChannelSource mSource;

    /**
     * Test tuner controller that delivers buffers through the normal tuner broadcast, only when the test asks.
     */
    private static class ManualTunerController extends TestTunerController
    {
        void deliver()
        {
            receive(new FloatNativeBuffer(new float[SAMPLES_PER_BUFFER * 2], System.currentTimeMillis(),
                TestTunerController.SAMPLE_RATE / 1000.0f));
        }

        @Override
        public void addBufferListener(Listener<INativeBuffer> listener)
        {
            mNativeBufferBroadcaster.addListener(listener);
        }

        @Override
        public void removeBufferListener(Listener<INativeBuffer> listener)
        {
            mNativeBufferBroadcaster.removeListener(listener);
        }

        @Override
        public boolean hasBufferListeners()
        {
            return mNativeBufferBroadcaster.hasListeners();
        }
    }

    private static class ManualTuner extends Tuner
    {
        ManualTuner(ManualTunerController controller)
        {
            super(controller, new LoggingTunerErrorListener(), ChannelizerType.POLYPHASE);
        }

        @Override public int getMaximumUSBBitsPerSecond() { return 0; }
        @Override public String getUniqueID() { return NAME; }
        @Override public TunerClass getTunerClass() { return TunerClass.TEST_TUNER; }
        @Override public TunerType getTunerType() { return TunerType.TEST; }
        @Override public String getPreferredName() { return NAME; }
        @Override public double getSampleSize() { return 16.0; }
    }

    private static DiscoveredTuner discovered(Tuner tuner)
    {
        return new DiscoveredTuner()
        {
            {
                mTuner = tuner;
            }

            @Override public TunerClass getTunerClass() { return TunerClass.TEST_TUNER; }
            @Override public String getId() { return NAME; }
            @Override public void start() { }
        };
    }

    @AfterEach
    void stopSource()
    {
        if(mSource != null)
        {
            mSource.stop();
        }
    }

    /**
     * Delivers buffers for the duration, running the monitor check every 100 ms.
     */
    private static void deliverFor(ManualTunerController controller, TunerStreamMonitor monitor, long millis)
        throws InterruptedException
    {
        long end = System.currentTimeMillis() + millis;

        while(System.currentTimeMillis() < end)
        {
            controller.deliver();
            Thread.sleep(50);
            monitor.check();
        }
    }

    /**
     * Waits for the duration without delivering, running the monitor check every 100 ms.
     */
    private static void silentFor(TunerStreamMonitor monitor, long millis) throws InterruptedException
    {
        long end = System.currentTimeMillis() + millis;

        while(System.currentTimeMillis() < end)
        {
            Thread.sleep(100);
            monitor.check();
        }
    }

    /**
     * Test: a flowing stream is not reported, a tuner that stops delivering is reported at hand-off 1 with the
     * channelizer and channel counts in the report, and the report clears when the tuner delivers again.
     */
    @Test
    void reportsTunerStopAndRecovery() throws Exception
    {
        ManualTunerController controller = new ManualTunerController();
        ManualTuner tuner = new ManualTuner(controller);
        TunerStreamMonitor monitor = new TunerStreamMonitor(() -> List.of(discovered(tuner)), 1, 0);

        mSource = tuner.getChannelSourceManager().getSource(new TunerChannel(controller.getFrequency() + 100_000, 12500),
            SPECIFICATION, "monitor test");
        assertNotNull(mSource);
        AtomicLong channelSamples = new AtomicLong();
        mSource.setListener((Listener<ComplexSamples>)samples -> channelSamples.addAndGet(samples.i().length));
        mSource.start();
        assertTrue(controller.hasBufferListeners(), "the channel starts the tuner stream");

        deliverFor(controller, monitor, 1500);
        assertNull(monitor.getStalledAt(NAME), "a flowing stream is not reported");
        assertTrue(controller.getTunerOutputCounter().getBuffers() > 0);
        assertTrue(((PolyphaseChannelSource)mSource).getChannelOutputCounter().getBuffers() > 0,
            "the channel counter sees the channel's samples");
        assertTrue(channelSamples.get() > 0);

        silentFor(monitor, 1500);
        String stalledAt = monitor.getStalledAt(NAME);
        assertNotNull(stalledAt, "a tuner that stops delivering is reported");
        assertTrue(stalledAt.startsWith("hand-off 1"), stalledAt);
        assertNotNull(TunerStreamEvents.getLast(), "the stop is reported for the USB / tuner error monitor");
        assertEquals(NAME + " - no samples for 1 s", TunerStreamEvents.getLast().detail());

        deliverFor(controller, monitor, 500);
        assertNull(monitor.getStalledAt(NAME), "the report clears when the tuner delivers again");
    }

    /**
     * Test: a tuner with no listeners (stream intentionally stopped) is never reported.
     */
    @Test
    void idleTunerIsNotReported() throws Exception
    {
        ManualTunerController controller = new ManualTunerController();
        ManualTuner tuner = new ManualTuner(controller);
        TunerStreamMonitor monitor = new TunerStreamMonitor(() -> List.of(discovered(tuner)), 1, 0);

        silentFor(monitor, 1500);
        assertNull(monitor.getStalledAt(NAME));
        assertEquals(0, controller.getTunerOutputCounter().getBuffers());
    }
}
