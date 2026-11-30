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

package io.github.dsheirer.gui.playlist.streaming;

import io.github.dsheirer.gui.control.IntegerTextField;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.layout.HBox;

/**
 * A length of time entered as a number plus a unit (seconds, minutes or hours).  The value is read and written in
 * milliseconds so stored settings don't change.  When a value is shown, the largest unit that fits it evenly is used,
 * so 28,800,000 ms shows as 8 Hours and 90,000 ms as 90 Seconds.
 */
public class DurationField extends HBox
{
    /**
     * Units offered in the drop-down
     */
    public enum Unit
    {
        SECONDS("Seconds", 1_000L),
        MINUTES("Minutes", 60_000L),
        HOURS("Hours", 3_600_000L);

        private final String mLabel;
        private final long mMillis;

        Unit(String label, long millis)
        {
            mLabel = label;
            mMillis = millis;
        }

        public long getMillis()
        {
            return mMillis;
        }

        @Override
        public String toString()
        {
            return mLabel;
        }
    }

    private final IntegerTextField mValueField = new IntegerTextField();
    private final ComboBox<Unit> mUnitComboBox = new ComboBox<>();

    /**
     * Constructs an instance
     */
    public DurationField()
    {
        super(8);
        setAlignment(Pos.CENTER_LEFT);
        mValueField.setPrefColumnCount(6);
        mValueField.setMaxWidth(100);
        mUnitComboBox.getItems().addAll(Unit.values());
        mUnitComboBox.getSelectionModel().select(Unit.SECONDS);
        getChildren().addAll(mValueField, mUnitComboBox);
    }

    /**
     * Runs the runnable whenever the user changes the number or the unit
     */
    public void setOnModified(Runnable runnable)
    {
        mValueField.textProperty().addListener((observable, oldValue, newValue) -> runnable.run());
        mUnitComboBox.valueProperty().addListener((observable, oldValue, newValue) -> runnable.run());
    }

    /**
     * Shows the value using the largest unit that fits it evenly.
     * @param millis to show
     */
    public void setMillis(long millis)
    {
        Unit unit = getUnitFor(millis);
        mUnitComboBox.getSelectionModel().select(unit);
        mValueField.set((int)Math.min(Integer.MAX_VALUE, Math.max(0, millis) / unit.getMillis()));
    }

    /**
     * @return the entered value in milliseconds, or 0 when nothing is entered
     */
    public long getMillis()
    {
        Integer value = mValueField.get();
        Unit unit = mUnitComboBox.getValue();
        return (value == null ? 0L : Math.max(0, value)) * (unit == null ? Unit.SECONDS : unit).getMillis();
    }

    /**
     * Largest unit that divides the value evenly, or seconds for zero or values that aren't whole seconds
     */
    public static Unit getUnitFor(long millis)
    {
        if(millis > 0)
        {
            if(millis % Unit.HOURS.getMillis() == 0)
            {
                return Unit.HOURS;
            }

            if(millis % Unit.MINUTES.getMillis() == 0)
            {
                return Unit.MINUTES;
            }
        }

        return Unit.SECONDS;
    }
}
