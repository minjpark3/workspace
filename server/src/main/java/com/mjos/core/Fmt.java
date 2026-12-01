package com.mjos.core;

import java.math.BigDecimal;
import java.text.DecimalFormat;

public final class Fmt {
    private Fmt() {}

    private static final DecimalFormat WON = new DecimalFormat("#,##0");
    private static final DecimalFormat QTY = new DecimalFormat("#,##0.#");

    public static String won(BigDecimal v) {
        return WON.format(v == null ? BigDecimal.ZERO : v) + "원";
    }

    public static String won(long v) {
        return WON.format(v) + "원";
    }

    public static String qty(BigDecimal v) {
        return QTY.format(v == null ? BigDecimal.ZERO : v);
    }

    public static String minutes(long min) {
        if (min < 60) return min + "분";
        return (min / 60) + "시간" + (min % 60 == 0 ? "" : " " + (min % 60) + "분");
    }
}
