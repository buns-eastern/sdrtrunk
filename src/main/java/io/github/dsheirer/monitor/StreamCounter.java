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

import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts the sample buffers passing one point of a tuner's sample pipeline and remembers when the last one passed,
 * so that the tuner stream monitor can tell where a sample stream stopped.  Cheap enough to call for every buffer.
 */
public class StreamCounter
{
    private final AtomicLong mBuffers = new AtomicLong();
    private final AtomicLong mSamples = new AtomicLong();
    private volatile long mLastNanos;
    private volatile long mMaxGapNanos;
    private final long mCreatedNanos = System.nanoTime();

    /**
     * Records a buffer passing this point.
     * @param sampleCount in the buffer
     */
    public void add(int sampleCount)
    {
        mBuffers.incrementAndGet();
        mSamples.addAndGet(sampleCount);
        long now = System.nanoTime();
        long last = mLastNanos;

        if(last != 0 && now - last > mMaxGapNanos)
        {
            mMaxGapNanos = now - last;
        }

        mLastNanos = now;
    }

    /**
     * Longest time between two buffers since the last call to resetMaxGap(), in nanoseconds.  A gap is counted
     * when the buffer that ends it arrives.
     */
    public long getMaxGapNanos()
    {
        return mMaxGapNanos;
    }

    /**
     * Starts a new longest-gap measurement.  A gap already in progress is still counted when it ends.
     */
    public void resetMaxGap()
    {
        mMaxGapNanos = 0;
    }

    /**
     * Buffers counted since this counter was created.
     */
    public long getBuffers()
    {
        return mBuffers.get();
    }

    /**
     * Samples counted since this counter was created.
     */
    public long getSamples()
    {
        return mSamples.get();
    }

    /**
     * System.nanoTime() of the last buffer, or 0 if none has passed yet.
     */
    public long getLastNanos()
    {
        return mLastNanos;
    }

    /**
     * System.nanoTime() when this counter was created.
     */
    public long getCreatedNanos()
    {
        return mCreatedNanos;
    }

    /**
     * Milliseconds since the last buffer passed, or -1 if none has passed yet.  A buffer that passed after
     * nowNanos was read counts as 0 ms ago.
     * @param nowNanos current System.nanoTime()
     */
    public long getMillisecondsSinceLast(long nowNanos)
    {
        long last = mLastNanos;
        return last == 0 ? -1 : Math.max(0, (nowNanos - last) / 1_000_000);
    }
}
