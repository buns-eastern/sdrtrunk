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

package io.github.dsheirer.audio;

import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.identifier.configuration.FrequencyConfigurationIdentifier;
import io.github.dsheirer.identifier.configuration.SiteConfigurationIdentifier;
import io.github.dsheirer.identifier.configuration.SystemConfigurationIdentifier;
import io.github.dsheirer.module.decode.BitErrorReport;
import io.github.dsheirer.module.decode.SignalQualityMeter;
import io.github.dsheirer.module.decode.p25.identifier.radio.APCO25RadioIdentifier;
import io.github.dsheirer.module.decode.p25.identifier.talkgroup.APCO25Talkgroup;
import io.github.dsheirer.settings.duplicate.TestCallManagementProvider;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Voice channel bit error rates and the duplicate call pick that uses them: the speaker keeps the copy that arrived
 * first, while recording and streaming take the copy on the voice channel with the clearly lower bit error rate.
 */
public class VoiceChannelHealthTest
{
    private static final AliasList ALIAS_LIST = new AliasList("test");

    /**
     * Audio segment for a call on a voice channel, with its own bit error meter.
     */
    private static AudioSegment call(String system, String site, long frequency, SignalQualityMeter meter)
    {
        AudioSegment segment = new AudioSegment(ALIAS_LIST, 0);
        segment.addIdentifier(SystemConfigurationIdentifier.create(system));
        segment.addIdentifier(SiteConfigurationIdentifier.create(site));
        segment.addIdentifier(FrequencyConfigurationIdentifier.create(frequency));
        segment.addIdentifier(APCO25Talkgroup.create(2001));
        segment.addIdentifier(APCO25RadioIdentifier.createFrom(7810));
        segment.setSignalQualityMeter(meter);
        segment.recordAudioProperty().set(true);
        return segment;
    }

    /**
     * Teaches the table a channel's bit error rate with finished calls.
     */
    private static void learn(String system, String site, long frequency, int errorsPer1000, int calls)
    {
        for(int x = 0; x < calls; x++)
        {
            SignalQualityMeter meter = new SignalQualityMeter();
            AudioSegment segment = call(system, site, frequency, meter);
            meter.add(new BitErrorReport(errorsPer1000, 1000));
            VoiceChannelHealth.getInstance().record(segment);
        }
    }

    @Test
    void learnsEachChannelsRate()
    {
        learn("Learn", "A", 851_000_000L, 20, 5);
        learn("Learn", "B", 155_000_000L, 140, 5);

        SignalQualityMeter meter = new SignalQualityMeter();
        Double good = VoiceChannelHealth.getInstance().getBitErrorRate(call("Learn", "A", 851_000_000L, meter));
        Double bad = VoiceChannelHealth.getInstance().getBitErrorRate(call("Learn", "B", 155_000_000L, meter));
        assertNotNull(good);
        assertNotNull(bad);
        assertEquals(0.02, good, 0.0001);
        assertEquals(0.14, bad, 0.0001);
    }

    @Test
    void noRateUntilEnoughHistory()
    {
        learn("Short", "A", 851_000_000L, 20, 0);
        assertNull(VoiceChannelHealth.getInstance().getBitErrorRate(call("Short", "A", 851_000_000L,
            new SignalQualityMeter())));
    }

    @Test
    void callCountsOnlyItsOwnBitErrors()
    {
        SignalQualityMeter meter = new SignalQualityMeter();
        meter.add(new BitErrorReport(500, 1000));
        AudioSegment segment = call("Own", "A", 851_000_000L, meter);
        meter.add(new BitErrorReport(10, 1000));
        assertEquals(10, segment.getCallBitErrors());
        assertEquals(1000, segment.getCallBitsChecked());
    }

    /**
     * Runs the duplicate detector on two copies of the same call: the first to arrive, then the later one.
     */
    private static void detect(AudioSegment first, AudioSegment later) throws InterruptedException
    {
        DuplicateCallDetector detector = new DuplicateCallDetector(new TestCallManagementProvider(true, false));
        first.addAudio(new float[2]);
        detector.receive(first);
        TimeUnit.MILLISECONDS.sleep(60);
        later.addAudio(new float[2]);
        detector.receive(later);
        TimeUnit.MILLISECONDS.sleep(100);
        first.completeProperty().set(true);
        later.completeProperty().set(true);
    }

    @Test
    void laterCopyOnCleanerChannelGetsTheOutput() throws InterruptedException
    {
        learn("Pick", "B", 155_000_000L, 140, 5);
        learn("Pick", "A", 851_000_000L, 20, 5);

        AudioSegment siteB = call("Pick", "B", 155_000_000L, new SignalQualityMeter());
        AudioSegment siteA = call("Pick", "A", 851_000_000L, new SignalQualityMeter());
        detect(siteB, siteA);

        //Speaker keeps the copy that arrived first
        assertFalse(siteB.isDuplicate());
        assertTrue(siteA.isDuplicate());
        //Recording and streaming take the cleaner copy
        assertTrue(siteB.isOutputDuplicate());
        assertFalse(siteA.isOutputDuplicate());
    }

    @Test
    void firstCopyKeepsTheOutputWhenItsChannelIsCleaner() throws InterruptedException
    {
        learn("Keep", "A", 851_000_000L, 20, 5);
        learn("Keep", "B", 155_000_000L, 140, 5);

        AudioSegment siteA = call("Keep", "A", 851_000_000L, new SignalQualityMeter());
        AudioSegment siteB = call("Keep", "B", 155_000_000L, new SignalQualityMeter());
        detect(siteA, siteB);

        assertFalse(siteA.isOutputDuplicate());
        assertTrue(siteB.isOutputDuplicate());
    }

    @Test
    void firstComeWhenRatesAreClose() throws InterruptedException
    {
        learn("Close", "B", 155_000_000L, 25, 5);
        learn("Close", "A", 851_000_000L, 20, 5);

        AudioSegment siteB = call("Close", "B", 155_000_000L, new SignalQualityMeter());
        AudioSegment siteA = call("Close", "A", 851_000_000L, new SignalQualityMeter());
        detect(siteB, siteA);

        assertFalse(siteB.isOutputDuplicate());
        assertTrue(siteA.isOutputDuplicate());
    }

    @Test
    void firstComeWithoutHistory() throws InterruptedException
    {
        AudioSegment siteB = call("New", "B", 155_000_000L, new SignalQualityMeter());
        AudioSegment siteA = call("New", "A", 851_000_000L, new SignalQualityMeter());
        detect(siteB, siteA);

        assertFalse(siteB.isOutputDuplicate());
        assertTrue(siteA.isOutputDuplicate());
    }

    @Test
    void callsNotKeptShowOnlyTheirRates() throws InterruptedException
    {
        learn("Show", "A", 851_000_000L, 20, 5);
        learn("Show", "B", 155_000_000L, 140, 5);

        AudioSegment siteB = call("Show", "B", 155_000_000L, new SignalQualityMeter());
        AudioSegment siteA = call("Show", "A", 851_000_000L, new SignalQualityMeter());
        siteA.recordAudioProperty().set(false);
        siteB.recordAudioProperty().set(false);

        DuplicateCallDetector detector = new DuplicateCallDetector(new TestCallManagementProvider(true, false));
        siteB.addAudio(new float[2]);
        siteA.addAudio(new float[2]);
        detector.receive(siteB);
        detector.receive(siteA);
        TimeUnit.MILLISECONDS.sleep(100);

        //Not flagged, but each copy shows its channel's rate and no stream answer
        assertFalse(siteA.isDuplicate());
        assertFalse(siteB.isDuplicate());
        assertNotNull(siteA.getStreamDecision());
        assertNull(siteA.getStreamDecision().streamed());
        assertEquals(0.02, siteA.getStreamDecision().bitErrorRate(), 0.0001);
        assertEquals(0.14, siteB.getStreamDecision().bitErrorRate(), 0.0001);

        siteA.completeProperty().set(true);
        siteB.completeProperty().set(true);
    }

    @Test
    void recordedButNotStreamedShowsOnlyRates() throws InterruptedException
    {
        learn("Rec", "B", 155_000_000L, 140, 5);
        learn("Rec", "A", 851_000_000L, 20, 5);

        AudioSegment siteB = call("Rec", "B", 155_000_000L, new SignalQualityMeter());
        AudioSegment siteA = call("Rec", "A", 851_000_000L, new SignalQualityMeter());
        detect(siteB, siteA);

        assertNull(siteA.getStreamDecision().streamed());
        assertNull(siteB.getStreamDecision().streamed());
        assertFalse(siteA.isOutputDuplicate());
        assertTrue(siteB.isOutputDuplicate());
    }

    @Test
    void finishedCallsTeachTheTable() throws InterruptedException
    {
        //Each finished call is recorded through the duplicate detector
        for(int x = 0; x < 3; x++)
        {
            SignalQualityMeter meterA = new SignalQualityMeter();
            SignalQualityMeter meterB = new SignalQualityMeter();
            AudioSegment siteA = call("Teach", "A", 851_000_000L, meterA);
            AudioSegment siteB = call("Teach", "B", 155_000_000L, meterB);
            meterA.add(new BitErrorReport(30, 1000));
            meterB.add(new BitErrorReport(200, 1000));
            detect(siteA, siteB);
        }

        assertEquals(0.03, VoiceChannelHealth.getInstance().getBitErrorRate(call("Teach", "A", 851_000_000L,
            new SignalQualityMeter())), 0.0001);
        assertEquals(0.20, VoiceChannelHealth.getInstance().getBitErrorRate(call("Teach", "B", 155_000_000L,
            new SignalQualityMeter())), 0.0001);
    }
}
