/*
 * *****************************************************************************
 * Copyright (C) 2014-2024 Dennis Sheirer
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

package io.github.dsheirer.audio.broadcast;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Keeps a call upload service from being flooded, and retries uploads that fail for a reason that may clear up.
 *
 * <ul>
 *     <li>At most {@link #MAX_IN_FLIGHT} uploads are in progress at once, so a backlog (for example after the internet
 *     connection comes back) goes out a few calls at a time instead of all at once.</li>
 *     <li>After an upload fails with a network error, a timeout, "too many requests" or a server error, uploading
 *     pauses and the call goes back to the front of the queue.  The pause starts at 5 seconds and doubles after each
 *     failure in a row, up to 2 minutes, unless the server says how long to wait.  A successful upload resets it.</li>
 *     <li>A call keeps being retried until it's older than the Max Recording Age, except when other calls upload fine
 *     while this one keeps failing: after {@link #MAX_STRIKES} such failures it's dropped, so one call the server
 *     can't take doesn't hold up the queue.</li>
 * </ul>
 */
public class UploadPacer
{
    public static final int MAX_IN_FLIGHT = 3;
    private static final long INITIAL_PAUSE_MS = 5_000;
    private static final long MAX_PAUSE_MS = 120_000;
    private static final long MAX_RETRY_AFTER_MS = 300_000;
    public static final int MAX_STRIKES = 3;

    private final AtomicInteger mInFlight = new AtomicInteger();
    private volatile long mResumeAt = 0;
    private long mPause = INITIAL_PAUSE_MS;
    private long mSuccesses = 0;
    private final Map<Object,long[]> mFailures = new WeakHashMap<>();
    private final LongSupplier mClock;

    /**
     * Constructs an instance
     */
    public UploadPacer()
    {
        this(System::currentTimeMillis);
    }

    /**
     * Constructs an instance with a clock, for testing
     */
    UploadPacer(LongSupplier clock)
    {
        mClock = clock;
    }

    /**
     * @return true when another upload can start now
     */
    public boolean canSend()
    {
        return mInFlight.get() < MAX_IN_FLIGHT && mClock.getAsLong() >= mResumeAt;
    }

    /**
     * Notes that an upload started.
     */
    public void started()
    {
        mInFlight.incrementAndGet();
    }

    /**
     * Notes that an upload finished successfully, or finished in a way that retrying won't change.
     */
    public synchronized void finished(boolean success)
    {
        mInFlight.decrementAndGet();

        if(success)
        {
            mPause = INITIAL_PAUSE_MS;
            mSuccesses++;
        }
    }

    /**
     * Notes that an upload failed in a way that may work later. Uploading pauses, unless other calls are uploading
     * fine and this one keeps failing, in which case the server has a problem with this call and it's dropped so it
     * can't hold up the rest of the queue.
     * @param call that failed
     * @param response from the server, or null when the request didn't get a response
     * @return true to retry the call, false to drop it
     */
    public synchronized boolean failed(Object call, HttpResponse<?> response)
    {
        mInFlight.decrementAndGet();

        long[] history = mFailures.get(call);

        if(history == null)
        {
            history = new long[]{mSuccesses, 0};
            mFailures.put(call, history);
        }
        else
        {
            if(mSuccesses > history[0])
            {
                history[1]++;
            }

            history[0] = mSuccesses;
        }

        if(history[1] >= MAX_STRIKES)
        {
            mFailures.remove(call);
            return false;
        }

        long now = mClock.getAsLong();
        long retryAfter = getRetryAfterMillis(response);
        long pause = retryAfter > 0 ? Math.min(retryAfter, MAX_RETRY_AFTER_MS) : mPause;

        if(retryAfter > 0)
        {
            mResumeAt = Math.max(mResumeAt, now + pause);
        }
        //Uploads that were already under way when the pause started don't make it longer
        else if(now >= mResumeAt)
        {
            mResumeAt = now + pause;
            mPause = Math.min(mPause * 2, MAX_PAUSE_MS);
        }

        return true;
    }

    /**
     * @return milliseconds until uploading resumes, or 0 when it isn't paused
     */
    public long getPauseRemaining()
    {
        return Math.max(0, mResumeAt - mClock.getAsLong());
    }

    /**
     * Indicates if an upload that failed should be retried: no response (network error or timeout), or a response
     * saying the server timed out, is too busy, or had an error.
     */
    public static boolean isRetryable(Throwable throwable, HttpResponse<?> response)
    {
        if(throwable != null || response == null)
        {
            return true;
        }

        int code = response.statusCode();
        return code == 408 || code == 425 || code == 429 || code >= 500;
    }

    /**
     * Wait the server asked for in a Retry-After header, in seconds, or 0.
     */
    private static long getRetryAfterMillis(HttpResponse<?> response)
    {
        if(response == null)
        {
            return 0;
        }

        try
        {
            return response.headers().firstValue("Retry-After").map(value -> Long.parseLong(value.trim()) * 1000)
                .orElse(0L);
        }
        catch(NumberFormatException e)
        {
            return 0;
        }
    }
}
