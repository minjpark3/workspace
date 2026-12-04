package com.mjos.core.home;

/** 앱의 기능 영역. 홈 할 일·일정에 어느 영역에서 왔는지 표시한다. */
public enum Area {
    THREE_D("3D"), INTERIOR("인테리어"), CONTENT("콘텐츠"), STUDY("공부"), PERSONAL("개인");

    public final String label;

    Area(String label) {
        this.label = label;
    }
}
