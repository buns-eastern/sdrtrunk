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
package io.github.dsheirer.module.decode.opensky;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import io.github.dsheirer.dsp.filter.ChannelFilterDesigner;
import io.github.dsheirer.dsp.filter.FilterFactory;
import io.github.dsheirer.dsp.window.WindowType;
import io.github.dsheirer.module.decode.DecoderType;
import io.github.dsheirer.module.decode.config.DecodeConfigJMBE;
import io.github.dsheirer.source.tuner.channel.ChannelSpecification;

/**
 * OpenSky configuration, for a 25 kHz channel with four timeslots.
 */
public class DecodeConfigOpenSky extends DecodeConfigJMBE
{
    static final ChannelFilter FILTER = new ChannelFilter(50000, 10000, 12500);

    /**
     * OpenSky channel filter: the decoder filters its channel samples with it.
     * @param sampleRate minimum channel sample rate in hertz
     * @param passFrequency pass band edge in hertz
     * @param stopFrequency stop band edge in hertz
     */
    record ChannelFilter(double sampleRate, double passFrequency, double stopFrequency)
    {
        /**
         * Low pass filter taps for the sample rate: a remez design when its response is good, otherwise a windowed
         * sinc filter.
         */
        float[] getTaps(double rate)
        {
            try
            {
                float[] taps = FilterFactory.getRemezLowPass(rate, passFrequency, stopFrequency);

                if(taps != null && ChannelFilterDesigner.isValidFilterResponse(taps, rate, (int)passFrequency,
                    (int)stopFrequency))
                {
                    return taps;
                }
            }
            catch(IllegalStateException ise)
            {
                //Use the windowed sinc filter
            }

            return FilterFactory.getLowPass(rate, (int)passFrequency, (int)stopFrequency, 60, WindowType.HAMMING, true);
        }
    }

    @JacksonXmlProperty(isAttribute = true, localName = "type", namespace = "http://www.w3.org/2001/XMLSchema-instance")
    @Override
    public DecoderType getDecoderType()
    {
        return DecoderType.OPENSKY;
    }

    @JsonIgnore
    @Override
    public int getTimeslotCount()
    {
        return OpenSkyMessage.TIMESLOTS;
    }

    @JsonIgnore
    @Override
    public int[] getTimeslots()
    {
        return new int[]{1, 2, 3, 4};
    }

    @JsonIgnore
    @Override
    public ChannelSpecification getChannelSpecification()
    {
        return new ChannelSpecification(FILTER.sampleRate(), 25000, FILTER.passFrequency(), FILTER.stopFrequency());
    }
}
