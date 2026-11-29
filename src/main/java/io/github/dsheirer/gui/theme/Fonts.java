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

package io.github.dsheirer.gui.theme;

import javafx.scene.text.Font;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;

/**
 * Loads the Inter font bundled with the application (SIL Open Font License, see /fonts/inter/LICENSE.txt) so the user
 * interface looks the same on every operating system.  When the font can't be loaded, the system font is used.
 */
public final class Fonts
{
    private static final Logger mLog = LoggerFactory.getLogger(Fonts.class);
    public static final String FAMILY = "Inter";
    private static final String[] FILES = {"Inter-Regular.ttf", "Inter-Italic.ttf", "Inter-SemiBold.ttf",
        "Inter-Bold.ttf"};
    private static volatile boolean sLoaded = false;

    private Fonts()
    {
    }

    /**
     * Loads the bundled font files.  Call once the JavaFX toolkit is running, before the windows open.
     */
    public static synchronized void load()
    {
        if(sLoaded)
        {
            return;
        }

        boolean regular = false;

        for(String file: FILES)
        {
            try(InputStream stream = Fonts.class.getResourceAsStream("/fonts/inter/" + file))
            {
                Font font = stream != null ? Font.loadFont(stream, 12) : null;

                if(font == null)
                {
                    mLog.warn("Couldn't load bundled font [" + file + "]");
                }
                else if(file.equals("Inter-Regular.ttf"))
                {
                    regular = FAMILY.equals(font.getFamily());
                }
            }
            catch(Exception e)
            {
                mLog.warn("Couldn't load bundled font [" + file + "]", e);
            }
        }

        sLoaded = regular;

        if(!sLoaded)
        {
            mLog.warn("Bundled font isn't available - using the system font");
        }
    }

    /**
     * @return true when the bundled font loaded and can be used
     */
    public static boolean isLoaded()
    {
        return sLoaded;
    }
}
