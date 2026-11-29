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


package io.github.dsheirer.gui.playlist.radioreference;

import io.github.dsheirer.module.decode.config.ChannelToneFilter;
import io.github.dsheirer.module.decode.ctcss.CTCSSCode;
import io.github.dsheirer.module.decode.dcs.DCSCode;
import io.github.dsheirer.module.decode.nbfm.DecodeConfigNBFM;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Imported tones land in the NBFM channel's tone filter the same way the channel editor saves them.
 */
public class RadioReferenceApplyToneTest
{
    @Test
    void ctcssToneSetsToneFilter()
    {
        DecodeConfigNBFM config = new DecodeConfigNBFM();
        RadioReferenceChannelFactory.applyTone(config, "94.8 PL", 155000000L, "test");
        assertTrue(config.isToneFilterEnabled());
        assertEquals(1, config.getToneFilters().size());
        ChannelToneFilter filter = config.getToneFilters().get(0);
        assertEquals(ChannelToneFilter.ToneType.CTCSS, filter.getToneType());
        assertEquals(CTCSSCode.TONE_ZA, filter.getCTCSSCode());
    }

    @Test
    void dcsToneSetsToneFilter()
    {
        DecodeConfigNBFM config = new DecodeConfigNBFM();
        RadioReferenceChannelFactory.applyTone(config, "023 DPL", 155000000L, "test");
        assertTrue(config.isToneFilterEnabled());
        assertEquals(DCSCode.N023, config.getToneFilters().get(0).getDCSCode());
    }

    @Test
    void carrierSquelchAndUnknownTonesLeaveChannelOpen()
    {
        for(String tone: new String[]{"CSQ", "bogus", "", null})
        {
            DecodeConfigNBFM config = new DecodeConfigNBFM();
            RadioReferenceChannelFactory.applyTone(config, tone, 155000000L, "test");
            assertFalse(config.isToneFilterEnabled());
            assertTrue(config.getToneFilters().isEmpty());
        }
    }
}
