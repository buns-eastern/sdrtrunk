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

package io.github.dsheirer.alias.id.broadcast;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import io.github.dsheirer.alias.Alias;
import io.github.dsheirer.alias.AliasFactory;
import io.github.dsheirer.audio.broadcast.AudioRecording;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.collections.ListChangeListener;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Per-alias stream delay
 */
public class BroadcastChannelDelayTest
{
    private static XmlMapper mapper()
    {
        XmlMapper mapper = new XmlMapper();
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper;
    }

    @Test
    void delayIsSavedWithThePlaylistOnlyWhenSet() throws Exception
    {
        Alias alias = new Alias("Test");
        alias.addAliasID(new BroadcastChannel("Stream A", 30));
        alias.addAliasID(new BroadcastChannel("Stream B"));

        String xml = mapper().writeValueAsString(alias);
        assertTrue(xml.contains("channel=\"Stream A\" delay=\"30\"") || xml.contains("delay=\"30\" channel=\"Stream A\""), xml);
        assertEquals(1, xml.split("delay=", -1).length - 1, "no delay attribute when there is no delay: " + xml);

        Alias loaded = mapper().readValue(xml, Alias.class);
        assertEquals(30, loaded.getBroadcastChannelDelay("Stream A"));
        assertEquals(0, loaded.getBroadcastChannelDelay("Stream B"));
    }

    @Test
    void olderPlaylistsWithoutADelayLoad() throws Exception
    {
        String xml = mapper().writeValueAsString(new BroadcastChannel("Stream A"));
        assertFalse(xml.contains("delay"), xml);
        Alias alias = new Alias("Test");
        alias.addAliasID(new BroadcastChannel("Stream A"));
        Alias loaded = mapper().readValue(mapper().writeValueAsString(alias), Alias.class);
        assertTrue(loaded.hasBroadcastChannel("Stream A"));
        assertEquals(0, loaded.getBroadcastChannelDelay("Stream A"));
    }

    @Test
    void changingTheDelayIsSeenByThePlaylist()
    {
        Alias alias = new Alias("Test");
        alias.addAliasID(new BroadcastChannel("Stream A"));
        AtomicInteger changes = new AtomicInteger();
        alias.aliasIds().addListener((ListChangeListener<Object>)c -> changes.incrementAndGet());

        alias.setBroadcastChannelDelay("Stream A", 45);
        assertEquals(45, alias.getBroadcastChannelDelay("Stream A"));
        assertEquals(1, changes.get());

        alias.setBroadcastChannelDelay("Stream A", 45);
        assertEquals(1, changes.get(), "no change, no save");

        alias.setBroadcastChannelDelay("Stream B", 10);
        assertFalse(alias.hasBroadcastChannel("Stream B"), "only sets a delay on an existing link");
    }

    @Test
    void copiedAliasKeepsTheDelay()
    {
        BroadcastChannel copy = (BroadcastChannel)AliasFactory.copyOf(new BroadcastChannel("Stream A", 20));
        assertEquals(20, copy.getDelay());
    }

    @Test
    void longestDelayWinsWhenTwoAliasesStreamToTheSamePlace()
    {
        Set<BroadcastChannel> set = new HashSet<>();
        BroadcastChannel.addKeepingLongestDelay(set, List.of(new BroadcastChannel("A", 10), new BroadcastChannel("B")));
        BroadcastChannel.addKeepingLongestDelay(set, List.of(new BroadcastChannel("A", 60), new BroadcastChannel("B")));
        BroadcastChannel.addKeepingLongestDelay(set, List.of(new BroadcastChannel("A", 5)));

        assertEquals(2, set.size());
        AudioRecording recording = new AudioRecording(Path.of("x.mp3"), set, null, 0, 1000);
        assertEquals(60_000, recording.getDelay("A"));
        assertEquals(0, recording.getDelay("B"));
        assertEquals(0, recording.getDelay("C"));
    }
}
