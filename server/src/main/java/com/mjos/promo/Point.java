package com.mjos.promo;

/** 핵심 내용 한 줄. needsCheck(법규·수치)는 ok(MJ님 확인)가 되어야 승인할 수 있다 */
public record Point(String title, String detail, boolean needsCheck, String checkWhat, boolean ok) {}
