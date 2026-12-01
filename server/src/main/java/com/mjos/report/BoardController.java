package com.mjos.report;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 웹 대시보드. 페이지(/board) 자체에는 데이터가 없고, 데이터(/api/board)는 X-API-Key 로 보호된다.
 * 홈서버에서는 Tailscale 주소로만 열리므로 휴대폰·맥북 Tailscale 앱으로 접속한다.
 */
@RestController
public class BoardController {

    private final BoardService board;

    public BoardController(BoardService board) {
        this.board = board;
    }

    @GetMapping(value = {"/", "/board"}, produces = MediaType.TEXT_HTML_VALUE)
    public String page() throws IOException {
        return new ClassPathResource("board/index.html").getContentAsString(StandardCharsets.UTF_8);
    }

    @GetMapping("/api/board")
    public BoardService.Board data() {
        return board.build();
    }
}
