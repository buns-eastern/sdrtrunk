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

package io.github.dsheirer.source.tuner.configuration;

import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.source.tuner.TunerType;
import io.github.dsheirer.source.tuner.hydrasdr.HydraSdrTunerConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tuner settings follow a USB tuner's serial number across USB ports and computers.
 */
public class TunerConfigurationSerialTest
{
    private static String unique(String label)
    {
        return label + " " + System.nanoTime();
    }

    @Test
    public void settingsSavedForAPortAreCopiedToTheSerialNumber()
    {
        TunerConfigurationManager manager = new TunerConfigurationManager(new Settings());
        String oldPort = unique("HYDRASDR USB Bus:1 Port:4");
        String serial = unique("A1B2C3D4");
        HydraSdrTunerConfiguration saved = new HydraSdrTunerConfiguration(oldPort);
        saved.setLNAGain(11);
        saved.setMixerGain(7);
        saved.setFrequency(155_000_000);
        saved.setFrequencyCorrection(0.65);
        manager.addTunerConfiguration(saved);

        //Same port, first run of this build: the port settings are copied to the serial number
        TunerConfiguration first = manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D, oldPort, serial);
        assertNotSame(saved, first);
        assertEquals(serial, first.getUniqueID());
        assertTrue(first instanceof HydraSdrTunerConfiguration);
        assertEquals(11, ((HydraSdrTunerConfiguration)first).getLNAGain());
        assertEquals(7, ((HydraSdrTunerConfiguration)first).getMixerGain());
        assertEquals(155_000_000, first.getFrequency());
        assertEquals(0.65, first.getFrequencyCorrection(), 0.0001);

        //The port settings stay for an earlier build
        assertSame(saved, manager.getTunerConfiguration(TunerType.HYDRASDR_R828D, oldPort));

        //Another port (or another computer): found by serial number
        String newPort = unique("HYDRASDR USB Bus:2 Port:1");
        assertSame(first, manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D, newPort, serial));
    }

    @Test
    public void newTunerGetsSettingsUnderItsSerialNumber()
    {
        TunerConfigurationManager manager = new TunerConfigurationManager(new Settings());
        String serial = unique("FEEDBEEF");
        TunerConfiguration config = manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D,
            unique("HYDRASDR USB Bus:3 Port:2"), serial);
        assertEquals(serial, config.getUniqueID());
    }

    @Test
    public void noSerialNumberStaysWithThePort()
    {
        TunerConfigurationManager manager = new TunerConfigurationManager(new Settings());
        String port = unique("RTL-2832 USB Bus:1 Port:3");
        TunerConfiguration config = manager.resolveTunerConfiguration(TunerType.RAFAELMICRO_R820T, port, null);
        assertEquals(port, config.getUniqueID());
    }

    @Test
    public void duplicateSerialNumbersStayWithTheirPorts()
    {
        TunerConfigurationManager manager = new TunerConfigurationManager(new Settings());
        String serial = unique("RTL2832/R820T 00000001");
        assertTrue(manager.claimSerial(TunerType.RAFAELMICRO_R820T, serial, "port a", () -> true));
        assertTrue(manager.claimSerial(TunerType.RAFAELMICRO_R820T, serial, "port a", () -> true));

        //Both dongles plugged in at once
        assertFalse(manager.claimSerial(TunerType.RAFAELMICRO_R820T, serial, "port b", () -> true));

        //Released by a status change
        manager.releaseSerials("port a");
        assertTrue(manager.claimSerial(TunerType.RAFAELMICRO_R820T, serial, "port b", () -> true));
    }

    @Test
    public void tunerMovedToAnotherPortWhileRunningKeepsItsSettings()
    {
        TunerConfigurationManager manager = new TunerConfigurationManager(new Settings());
        String serial = unique("36B463DC-35282FC7");
        String port1 = unique("HYDRASDR USB Bus:1 Port:1");
        String port2 = unique("HYDRASDR USB Bus:3 Port:1");
        String port3 = unique("HYDRASDR USB Bus:2 Port:4");
        boolean[] running = {true, true, true};

        assertTrue(manager.claimSerial(TunerType.HYDRASDR_R828D, serial, port1, () -> running[0]));
        TunerConfiguration first = manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D, port1, serial);
        ((HydraSdrTunerConfiguration)first).setLNAGain(9);

        //Unplugged: the tuner stops, with no status change sent
        running[0] = false;
        assertTrue(manager.claimSerial(TunerType.HYDRASDR_R828D, serial, port2, () -> running[1]));
        assertSame(first, manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D, port2, serial));

        running[1] = false;
        assertTrue(manager.claimSerial(TunerType.HYDRASDR_R828D, serial, port3, () -> running[2]));
        assertSame(first, manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D, port3, serial));

        //Back to the first port
        running[2] = false;
        running[0] = true;
        assertTrue(manager.claimSerial(TunerType.HYDRASDR_R828D, serial, port1, () -> running[0]));
        assertEquals(9, ((HydraSdrTunerConfiguration)manager.resolveTunerConfiguration(TunerType.HYDRASDR_R828D,
            port1, serial)).getLNAGain());
    }

    @Test
    public void serialKeys()
    {
        assertTrue(TunerConfigurationManager.isSerialKey("A1B2C3D4E5F60718", "HYDRASDR"));
        assertTrue(TunerConfigurationManager.isSerialKey("RTL2832/R820T 00000102", "RTL2832"));
        assertFalse(TunerConfigurationManager.isSerialKey("RTL-2832 USB Bus:1 Port:3", "RTL2832"));
        assertFalse(TunerConfigurationManager.isSerialKey("HydraSDR RFOne", "HYDRASDR"));
        assertFalse(TunerConfigurationManager.isSerialKey("Airspy", "AIRSPY"));
        assertFalse(TunerConfigurationManager.isSerialKey("RTL2832 3", "RTL2832"));
        assertFalse(TunerConfigurationManager.isSerialKey(" ", "RTL2832"));
        assertFalse(TunerConfigurationManager.isSerialKey(null, "RTL2832"));
    }
}
