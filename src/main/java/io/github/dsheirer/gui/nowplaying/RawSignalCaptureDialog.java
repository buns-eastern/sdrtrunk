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

package io.github.dsheirer.gui.nowplaying;

import java.math.BigDecimal;
import java.util.Optional;
import javafx.event.ActionEvent;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Asks for the frequency and number of calls for a raw signal (baseband I/Q) capture
 */
public class RawSignalCaptureDialog
{
    /**
     * Frequency in hertz and number of calls
     */
    public record Request(long frequency, int calls)
    {
    }

    private RawSignalCaptureDialog()
    {
    }

    /**
     * Shows the dialog and waits for the answer
     * @param owner window
     * @param frequency in hertz to fill in, or null
     * @return the request, or empty when cancelled
     */
    public static Optional<Request> show(Window owner, Long frequency)
    {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("Record raw signal");
        dialog.setHeaderText(null);

        Label title = new Label("Record raw signal");
        title.setStyle("-fx-font-weight: bold; -fx-font-size: 1.15em;");
        Label description = new Label("Saves the raw radio signal of the next calls on one frequency. Used for " +
            "troubleshooting.");
        description.setWrapText(true);
        description.setMaxWidth(340);

        TextField frequencyField = new TextField(frequency != null && frequency > 0 ? formatMegahertz(frequency) : "");
        frequencyField.setPrefColumnCount(12);
        TextField callsField = new TextField("1");
        callsField.setPrefColumnCount(4);
        callsField.setMaxWidth(80);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.add(new Label("Frequency (MHz)"), 0, 0);
        grid.add(frequencyField, 1, 0);
        grid.add(new Label("Calls to record"), 0, 1);
        grid.add(callsField, 1, 1);

        VBox content = new VBox(10, title, description, grid);
        dialog.getDialogPane().setContent(content);

        ButtonType start = new ButtonType("Start", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, start);

        //Keep the dialog open, with the field outlined, until both entries are valid
        dialog.getDialogPane().lookupButton(start).addEventFilter(ActionEvent.ACTION, event -> {
            boolean frequencyOk = parseFrequency(frequencyField.getText()) > 0;
            boolean callsOk = parseCalls(callsField.getText()) > 0;
            frequencyField.setStyle(frequencyOk ? null : "-fx-border-color: -sdr-danger;");
            callsField.setStyle(callsOk ? null : "-fx-border-color: -sdr-danger;");

            if(!frequencyOk || !callsOk)
            {
                event.consume();
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();

        if(result.isPresent() && result.get() == start)
        {
            return Optional.of(new Request(parseFrequency(frequencyField.getText()), parseCalls(callsField.getText())));
        }

        return Optional.empty();
    }

    /**
     * Megahertz without trailing zeros, e.g. 154.0925
     */
    static String formatMegahertz(long frequency)
    {
        return new BigDecimal(frequency).movePointLeft(6).stripTrailingZeros().toPlainString();
    }

    /**
     * @return frequency in hertz for an entry in megahertz from 1 to 6000, or 0 when it isn't valid
     */
    static long parseFrequency(String text)
    {
        try
        {
            double megahertz = Double.parseDouble(text.trim());

            if(megahertz >= 1 && megahertz <= 6000)
            {
                return Math.round(megahertz * 1e6);
            }
        }
        catch(Exception e)
        {
            //Not a number
        }

        return 0;
    }

    /**
     * @return number of calls from 1 to 99, or 0 when it isn't valid
     */
    static int parseCalls(String text)
    {
        try
        {
            int calls = Integer.parseInt(text.trim());

            if(calls >= 1 && calls <= 99)
            {
                return calls;
            }
        }
        catch(Exception e)
        {
            //Not a whole number
        }

        return 0;
    }
}
