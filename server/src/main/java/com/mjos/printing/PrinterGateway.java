package com.mjos.printing;

import java.util.List;

/** 프린터 상태 수집 추상화. mock / homeassistant 두 구현. */
public interface PrinterGateway {

    enum State { IDLE, PRINTING, PAUSED, FINISHED, FAILED, OFFLINE, UNKNOWN }

    record Snapshot(String code, State state, int progress, int remainingMin, String jobName) {}

    List<Snapshot> fetch();
}
