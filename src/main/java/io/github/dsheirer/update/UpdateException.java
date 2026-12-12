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

package io.github.dsheirer.update;

/**
 * Update problem.  Each reason has its own message for the user.
 */
public class UpdateException extends Exception
{
    public enum Reason
    {
        /** Couldn't reach the release (no internet, GitHub down, nothing published) */
        NO_CONNECTION,
        /** The download stopped or failed partway */
        DOWNLOAD_STOPPED,
        /** The download didn't match its published checksum or wasn't a usable release */
        CHECK_FAILED,
        /** Not enough free disk space */
        DISK_SPACE
    }

    private final Reason mReason;

    public UpdateException(Reason reason, String detail)
    {
        super(detail);
        mReason = reason;
    }

    public UpdateException(Reason reason, String detail, Throwable cause)
    {
        super(detail, cause);
        mReason = reason;
    }

    public Reason getReason()
    {
        return mReason;
    }
}
