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

package io.github.dsheirer.audio.broadcast;

import io.github.dsheirer.alias.Alias;
import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.alias.id.broadcast.BroadcastChannel;
import io.github.dsheirer.alias.id.radio.Radio;
import io.github.dsheirer.alias.id.talkgroup.Talkgroup;
import io.github.dsheirer.alias.AliasModel;
import io.github.dsheirer.audio.AudioSegment;
import io.github.dsheirer.audio.IssiCallMergeManager;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.controller.channel.ChannelModel;
import io.github.dsheirer.dsp.oscillator.ScalarRealOscillator;
import io.github.dsheirer.identifier.configuration.SystemConfigurationIdentifier;
import io.github.dsheirer.identifier.talkgroup.TalkgroupIdentifier;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.settings.duplicate.IssiCallMergeEntry;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import io.github.dsheirer.identifier.Role;
import io.github.dsheirer.message.TimeslotMessage;
import io.github.dsheirer.module.decode.p25.identifier.radio.APCO25RadioIdentifier;
import io.github.dsheirer.module.decode.p25.identifier.talkgroup.APCO25Talkgroup;
import io.github.dsheirer.protocol.Protocol;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stream channels found from a call's current identifiers, with the fork's per-alias delay and ISSI call merge
 */
public class StreamChannelDiscoveryForkTest
{
    @Test
    void longestDelayIsKeptWhenTwoAliasesStreamToTheSamePlace()
    {
        AliasList aliasList = new AliasList("test");

        Alias talkgroup = new Alias("talkgroup");
        talkgroup.addAliasID(new Talkgroup(Protocol.APCO25, 200));
        talkgroup.addAliasID(new BroadcastChannel("Stream A", 30));
        aliasList.addAlias(talkgroup);

        Alias radio = new Alias("radio");
        radio.addAliasID(new Radio(Protocol.APCO25, 9999));
        radio.addAliasID(new BroadcastChannel("Stream A"));
        aliasList.addAlias(radio);

        AudioSegment audioSegment = new AudioSegment(aliasList, TimeslotMessage.TIMESLOT_0);
        audioSegment.addIdentifier(APCO25RadioIdentifier.createFrom(9999));
        audioSegment.addIdentifier(APCO25Talkgroup.create(200));

        Set<BroadcastChannel> channels = audioSegment.getBroadcastChannels();
        assertEquals(1, channels.size());
        AudioRecording recording = new AudioRecording(Path.of("x.mp3"), channels, null, 0, 1000);
        assertEquals(30_000, recording.getDelay("Stream A"));
    }

    @Test
    void issiMergedCallStreamsWithThePrimaryTalkgroupsStreams()
    {
        //The source system's alias for the talkgroup doesn't stream
        AliasList sourceAliasList = new AliasList("source");
        Alias source = new Alias("source");
        source.addAliasID(new Talkgroup(Protocol.APCO25, 500));
        sourceAliasList.addAlias(source);

        //The primary system's alias for its talkgroup does
        AliasList primaryAliasList = new AliasList("primary");
        Alias primary = new Alias("primary");
        primary.addAliasID(new Talkgroup(Protocol.APCO25, 700));
        primary.addAliasID(new BroadcastChannel("Primary Stream"));
        primaryAliasList.addAlias(primary);

        AudioSegment audioSegment = new AudioSegment(sourceAliasList, TimeslotMessage.TIMESLOT_0);
        audioSegment.addIdentifier(APCO25Talkgroup.create(500));
        assertFalse(audioSegment.hasBroadcastChannels());

        //What the ISSI call merge does: re-point the TO talkgroup and the alias list at the primary
        audioSegment.silentUpdateIdentifier(new APCO25Talkgroup(700, Role.TO));
        audioSegment.setAliasList(primaryAliasList);

        assertTrue(audioSegment.hasBroadcastChannels());
        assertEquals(Set.of(new BroadcastChannel("Primary Stream")), audioSegment.getBroadcastChannels());
    }

    /**
     * End to end through the real ISSI call merge and streaming managers: a source-system call on a redirected
     * talkgroup streams to the primary talkgroup's stream, with the primary's delay, tagged with the primary talkgroup.
     */
    @Test
    void issiMergedCallStreamsEndToEnd() throws Exception
    {
        Settings settings = new Settings();
        settings.getIssiCallMergeSettings().store(true, List.of(new IssiCallMergeEntry("SOURCE", 500, "PRIMARY", 700)));

        AliasModel aliasModel = new AliasModel();
        aliasModel.addAliasList("source");
        aliasModel.addAliasList("primary");
        Alias source = new Alias("source");
        source.setAliasListName("source");
        source.addAliasID(new Talkgroup(Protocol.APCO25, 500));
        aliasModel.addAlias(source);
        Alias primary = new Alias("primary");
        primary.setAliasListName("primary");
        primary.addAliasID(new Talkgroup(Protocol.APCO25, 700));
        primary.addAliasID(new BroadcastChannel("Primary Stream", 15));
        aliasModel.addAlias(primary);

        ChannelModel channelModel = new ChannelModel(aliasModel);
        Channel primaryChannel = new Channel("primary");
        primaryChannel.setSystem("PRIMARY");
        primaryChannel.setAliasListName("primary");
        channelModel.addChannel(primaryChannel);

        IssiCallMergeManager merge = new IssiCallMergeManager(settings, aliasModel, channelModel);

        List<AudioRecording> recordings = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        AudioStreamingManager streaming = new AudioStreamingManager(recording -> {
            recordings.add(recording);
            latch.countDown();
        }, BroadcastFormat.MP3, settings);
        streaming.start();

        try
        {
            AudioSegment audioSegment = new AudioSegment(aliasModel.getAliasList("source"), TimeslotMessage.TIMESLOT_0);
            audioSegment.addIdentifier(SystemConfigurationIdentifier.create("SOURCE"));
            audioSegment.addIdentifier(APCO25Talkgroup.create(500));
            assertFalse(audioSegment.hasBroadcastChannels(), "the source talkgroup doesn't stream");

            merge.receive(audioSegment);

            ScalarRealOscillator oscillator = new ScalarRealOscillator(1000, 8000);
            for(int x = 0; x < 20; x++)
            {
                audioSegment.addAudio(oscillator.generate(500));
            }
            audioSegment.completeProperty().set(true);
            streaming.receive(audioSegment);

            assertTrue(latch.await(5, TimeUnit.SECONDS), "the merged call wasn't streamed");
            AudioRecording recording = recordings.get(0);
            assertEquals(Set.of(new BroadcastChannel("Primary Stream")), Set.copyOf(recording.getBroadcastChannels()));
            assertEquals(15_000, recording.getDelay("Primary Stream"));
            assertEquals(700, ((TalkgroupIdentifier)recording.getIdentifierCollection().getToIdentifier()).getValue());
        }
        finally
        {
            streaming.stop();

            for(AudioRecording recording: recordings)
            {
                Files.deleteIfExists(recording.getPath());
            }
        }
    }
}
