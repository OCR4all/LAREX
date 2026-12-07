package de.uniwue.zpd.dachs.larex.backend.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ByteSizesTest {

    @Test
    void formatsWholeAndFractionalUnits() {
        assertEquals("0 B", ByteSizes.format(0));
        assertEquals("512 B", ByteSizes.format(512));
        assertEquals("100 MB", ByteSizes.format(104_857_600));
        assertEquals("480 MB", ByteSizes.format(503_316_480));
        assertEquals("1.5 GB", ByteSizes.format(1_610_612_736L));
        assertEquals("10 GB", ByteSizes.format(10_737_418_240L));
    }
}
