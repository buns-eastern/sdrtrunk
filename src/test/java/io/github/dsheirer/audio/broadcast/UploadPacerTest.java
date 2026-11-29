/*
 * *****************************************************************************
 * Copyright (C) 2014-2025 Dennis Sheirer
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

import com.sun.net.httpserver.HttpServer;
import io.github.dsheirer.alias.AliasModel;
import io.github.dsheirer.audio.broadcast.rdioscanner.RdioScannerBroadcaster;
import io.github.dsheirer.audio.broadcast.rdioscanner.RdioScannerConfiguration;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.identifier.IdentifierCollection;
import io.github.dsheirer.module.decode.p25.identifier.talkgroup.APCO25Talkgroup;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Upload pacing and retries for call upload services.
 */
public class UploadPacerTest
{
    @Test
    void limitsUploadsInProgress()
    {
        UploadPacer pacer = new UploadPacer();

        for(int x = 0; x < UploadPacer.MAX_IN_FLIGHT; x++)
        {
            assertTrue(pacer.canSend());
            pacer.started();
        }

        assertFalse(pacer.canSend());
        pacer.finished(true);
        assertTrue(pacer.canSend());
    }

    @Test
    void pausesAfterAFailureAndBacksOff()
    {
        AtomicLong now = new AtomicLong(1_000_000);
        UploadPacer pacer = new UploadPacer(now::get);
        Object call = new Object();

        pacer.started();
        assertTrue(pacer.failed(call, null));
        assertFalse(pacer.canSend());
        assertEquals(5000, pacer.getPauseRemaining());

        now.addAndGet(5000);
        assertTrue(pacer.canSend());
        pacer.started();
        assertTrue(pacer.failed(call, null));
        assertEquals(10000, pacer.getPauseRemaining());

        now.addAndGet(10000);
        pacer.started();
        pacer.finished(true);
        pacer.started();
        assertTrue(pacer.failed(new Object(), null));
        assertEquals(5000, pacer.getPauseRemaining(), "a successful upload resets the pause");
    }

    @Test
    void uploadsAlreadyUnderWayDontLengthenThePause()
    {
        AtomicLong now = new AtomicLong(1_000_000);
        UploadPacer pacer = new UploadPacer(now::get);

        for(int x = 0; x < UploadPacer.MAX_IN_FLIGHT; x++)
        {
            pacer.started();
        }

        for(int x = 0; x < UploadPacer.MAX_IN_FLIGHT; x++)
        {
            assertTrue(pacer.failed(new Object(), null));
        }

        assertEquals(5000, pacer.getPauseRemaining());
        now.addAndGet(5000);
        pacer.started();
        pacer.failed(new Object(), null);
        assertEquals(10000, pacer.getPauseRemaining());
    }

    @Test
    void dropsACallThatKeepsFailingWhileOthersUpload()
    {
        AtomicLong now = new AtomicLong(1_000_000);
        UploadPacer pacer = new UploadPacer(now::get);
        Object bad = new Object();

        pacer.started();
        assertTrue(pacer.failed(bad, null), "first failure is retried");

        for(int strike = 1; strike <= UploadPacer.MAX_STRIKES; strike++)
        {
            now.addAndGet(200_000);
            pacer.started();
            pacer.finished(true);
            pacer.started();
            boolean retry = pacer.failed(bad, null);
            assertEquals(strike < UploadPacer.MAX_STRIKES, retry, "strike " + strike);
        }
    }

    @Test
    void keepsRetryingWhileNothingUploads()
    {
        AtomicLong now = new AtomicLong(1_000_000);
        UploadPacer pacer = new UploadPacer(now::get);
        Object call = new Object();

        for(int x = 0; x < 50; x++)
        {
            now.addAndGet(200_000);
            pacer.started();
            assertTrue(pacer.failed(call, null), "an outage never drops calls; only age does");
        }

        assertEquals(120_000, pacer.getPauseRemaining(), "pause tops out at 2 minutes");
    }

    @Test
    void retriesOnlyFailuresThatMayClearUp()
    {
        assertTrue(UploadPacer.isRetryable(new IOException("down"), null));
        assertTrue(UploadPacer.isRetryable(null, null));
    }

    /**
     * Sends a backlog of calls to a local Rdio Scanner style server that is busy (503) for its first two uploads.
     * Every call must arrive, and no more than the limit may be uploading at once.
     */
    @Test
    void backlogGoesOutAFewAtATimeAndFailedUploadsAreRetried() throws Exception
    {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AtomicInteger busyReplies = new AtomicInteger();
        AtomicInteger imported = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.createContext("/api/call-upload", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
            String reply;
            int status = 200;

            if(!body.contains("name=\"talkgroup\""))
            {
                reply = "Incomplete call data: no talkgroup";
            }
            else
            {
                int now = active.incrementAndGet();
                maxActive.accumulateAndGet(now, Math::max);

                try
                {
                    Thread.sleep(150);
                }
                catch(InterruptedException ignored)
                {
                }

                active.decrementAndGet();

                if(busyReplies.get() < 2 && busyReplies.incrementAndGet() <= 2)
                {
                    status = 503;
                    reply = "busy";
                }
                else
                {
                    imported.incrementAndGet();
                    reply = "Call imported successfully.";
                }
            }

            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        RdioScannerConfiguration configuration = new RdioScannerConfiguration();
        configuration.setHost("http://127.0.0.1:" + server.getAddress().getPort() + "/api/call-upload");
        configuration.setApiKey("test");
        configuration.setSystemID(1);
        configuration.setMaximumRecordingAge(600_000);
        RdioScannerBroadcaster broadcaster = new RdioScannerBroadcaster(configuration, null, null, new AliasModel());

        List<Path> files = new ArrayList<>();
        int calls = 12;

        try
        {
            for(int x = 0; x < calls; x++)
            {
                Path file = Files.createTempFile("upload_pacer_test_", "_call.mp3");
                Files.write(file, new byte[1024]);
                files.add(file);
                List<Identifier> identifiers = new ArrayList<>();
                identifiers.add(APCO25Talkgroup.create(100 + x));
                AudioRecording recording = new AudioRecording(file, Collections.emptyList(),
                    new IdentifierCollection(identifiers), System.currentTimeMillis() - 1000, 1000);
                recording.addPendingReplay();
                broadcaster.receive(recording);
            }

            broadcaster.start();
            long deadline = System.currentTimeMillis() + 60_000;

            while(imported.get() < calls && System.currentTimeMillis() < deadline)
            {
                Thread.sleep(100);
            }

            assertEquals(calls, imported.get(), "every call uploaded, including the two that were retried");
            assertEquals(2, busyReplies.get());
            assertTrue(maxActive.get() <= UploadPacer.MAX_IN_FLIGHT, "uploads at once: " + maxActive.get());
            assertEquals(0, broadcaster.getAudioQueueSize());
        }
        finally
        {
            broadcaster.stop();
            server.stop(0);

            for(Path file: files)
            {
                Files.deleteIfExists(file);
            }
        }
    }
}
