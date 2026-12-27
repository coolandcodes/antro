package com.codedev.antro.compiler.frontend.typing;

import java.util.Locale;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Which checks `antroc` relaxes. See the notes on `--build-mode` in the README.
 */
public enum BuildMode {
    DEV, PROD;

    public static BuildMode of(String name) {
        return valueOf(name.toUpperCase(Locale.ROOT));
    }

    public boolean isProduction() {
        return this == PROD;
    }
}
