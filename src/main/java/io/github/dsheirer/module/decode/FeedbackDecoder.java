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

package io.github.dsheirer.module.decode;

import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.source.ISourceEventProvider;
import io.github.dsheirer.source.SourceEvent;

/**
 * Decoder that provides feedback to signal source(s) via SourceEvent broadcasts and supports registering source
 * event listeners.
 */
public abstract class FeedbackDecoder extends PrimaryDecoder implements ISourceEventProvider
{
    private static final double TWO_PI = 2 * Math.PI;
    private Listener<SourceEvent> mSourceEventListener;
    private Listener<Float> mSymbolListener;
    private Listener<BitErrorReport> mBitErrorListener;
    private SignalQualityMeter mSignalQualityMeter;
    private double mSampleRate;

    /**
     * Sets the decimated final sample rate that will be used for reporting decoder PLL errors.
     * @param rate in Hertz
     */
    protected void setDecimatedSampleRate(double rate)
    {
        mSampleRate = rate;
    }

    /**
     * Registers the listener to receive FEC bit error reports.
     * @param listener to receive bit error reports.
     */
    public void setBitErrorListener(Listener<BitErrorReport> listener)
    {
        mBitErrorListener = listener;
    }

    /**
     * Sets the meter that keeps running bit error counts for the processing chain, so each call can report its BER.
     */
    public void setSignalQualityMeter(SignalQualityMeter meter)
    {
        mSignalQualityMeter = meter;
    }

    /**
     * Removes any registered bit error report listener
     */
    public void removeBitErrorListener()
    {
        mBitErrorListener = null;
    }

    /**
     * Broadcasts the FEC bit error report to an optional registered listener.
     * @param report of checked bits and corrected bit errors.
     */
    public void broadcast(BitErrorReport report)
    {
        SignalQualityMeter meter = mSignalQualityMeter;

        if(meter != null)
        {
            meter.add(report);
        }

        if(mBitErrorListener != null)
        {
            mBitErrorListener.receive(report);
        }
    }

    /**
     * Protocol description suitable for display in the user interface
     * @return description
     */
    public abstract String getProtocolDescription();

    /**
     * Registers the listener to receive source events from this decoder
     */
    @Override
    public void setSourceEventListener(Listener<SourceEvent> listener)
    {
        mSourceEventListener = listener;
    }

    /**
     * Deregisters the listener from receiving source events from this decoder.
     */
    @Override
    public void removeSourceEventListener()
    {
        mSourceEventListener = null;
    }

    /**
     * Broadcasts the specified source event to the optional registered source event listener
     */
    public void broadcast(SourceEvent sourceEvent)
    {
        if(mSourceEventListener != null)
        {
            mSourceEventListener.receive(sourceEvent);
        }
    }

    /**
     * Processes the current phase-locked loop (PLL) measurement and sends to the channel frequency error manager to
     * correct the error by mixing the incoming sample stream to remove the error.
     *
     * Note: this source event error measurement is rebroadcast by the ProcessingChain and received by the
     * ChannelFrequencyErrorManager that lives within the TunerChannelSource where it adjusts the channel's mixer to
     * incrementally correct and drive the error toward zero in concert with the parent tuner's auto PPM correction.
     *
     * @param pllError as measured in the decoder, in Radians.
     */
    public void processPLLError(float pllError)
    {
        long correctionRequestHertz = (long)(mSampleRate / TWO_PI * pllError);
        broadcast(SourceEvent.frequencyCorrectionRequest(correctionRequestHertz));
    }

    /**
     * Registers the listener to receive demodulated symbols.
     * @param listener to receive symbols.
     */
    public void setSymbolListener(Listener<Float> listener)
    {
        mSymbolListener = listener;
    }

    /**
     * Removes any registered symbol listener
     */
    public void removeSymbolListener()
    {
        mSymbolListener = null;
    }

    /**
     * Broadcasts the demodulated symbol to a symbol listener.
     * @param symbol in range 0 to +/- PI radians
     */
    public void broadcast(float symbol)
    {
        if(mSymbolListener != null)
        {
            mSymbolListener.receive(symbol);
        }
    }
}
