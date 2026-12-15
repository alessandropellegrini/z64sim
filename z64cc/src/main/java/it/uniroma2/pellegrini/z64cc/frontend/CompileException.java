/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend;

public class CompileException extends RuntimeException {
    private final SourceLocation location;

    public CompileException(SourceLocation location, String message) {
        super((location != null ? location.toString() + ": " : "") + "error: " + message);
        this.location = location != null ? location : SourceLocation.UNKNOWN;
    }

    public CompileException(String message) {
        super("error: " + message);
        this.location = SourceLocation.UNKNOWN;
    }

    public SourceLocation getLocation() {
        return location;
    }
}
