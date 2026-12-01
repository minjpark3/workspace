package com.mjos.printing;

import com.mjos.config.MjosProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 실제 프린터 없이 전체 흐름을 확인하기 위한 가짜 데이터. 프린터마다 주기가 다르게 출력→완료→대기를 반복한다. */
@Component
@ConditionalOnProperty(name = "mjos.printers.mode", havingValue = "mock", matchIfMissing = true)
public class MockPrinterGateway implements PrinterGateway {

    private final MjosProperties props;

    public MockPrinterGateway(MjosProperties props) {
        this.props = props;
    }

    @Override
    public List<Snapshot> fetch() {
        long nowMin = System.currentTimeMillis() / 60_000;
        List<Snapshot> out = new ArrayList<>();
        int i = 0;
        for (var p : props.printers().list()) {
            int job = 60 + 45 * i;        // 출력 시간
            int cycle = job + 15;         // + 대기 15분
            long t = (nowMin + 17L * i) % cycle;
            if (t < job) {
                int progress = (int) (t * 100 / job);
                out.add(new Snapshot(p.code(), State.PRINTING, progress, (int) (job - t), "MOCK 출력 " + p.code()));
            } else if (t < job + 2) {
                out.add(new Snapshot(p.code(), State.FINISHED, 100, 0, "MOCK 출력 " + p.code()));
            } else {
                out.add(new Snapshot(p.code(), State.IDLE, 0, 0, null));
            }
            i++;
        }
        return out;
    }
}
