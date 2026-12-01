package com.mjos.core;

public enum Domain {
    PRINTING("3D 프린터"), INTERIOR("인테리어"), CONTENT("콘텐츠"), STUDY("공부"), CORE("공통");

    public final String label;

    Domain(String label) {
        this.label = label;
    }
}
