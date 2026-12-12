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
    private final long mCreatedNanos = System.nanoTime();

    /**
     * Records a buffer passing this point.
     * @param sampleCount in the buffer
     */
    public void add(int sampleCount)
    {
        mBuffers.incrementAndGet();
        mSamples.addAndGet(sampleCount);
        mLastNanos = System.nanoTime();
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
     * Milliseconds since the last buffer passed, or -1 if none has passed yet.
     * @param nowNanos current System.nanoTime()
     */
    public long getMillisecondsSinceLast(long nowNanos)
    {
        long last = mLastNanos;
        return last == 0 ? -1 : (nowNanos - last) / 1_000_000;
    }
}
