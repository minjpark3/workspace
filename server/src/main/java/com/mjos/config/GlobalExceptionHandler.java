package com.mjos.config;

import com.mjos.core.AuditLog;
import com.mjos.core.BusinessException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.sql.SQLException;

/**
 * 오류 응답은 모두 problem+json, 문구는 화면에 그대로 보여줄 수 있는 말로.
 * 잘못 보낸 요청(깨진 JSON, 모르는 값, 없는 주소·방식)은 4xx — 서버 오류로 기록하지 않는다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private final AuditLog audit;

    public GlobalExceptionHandler(AuditLog audit) {
        this.audit = audit;
    }

    @ExceptionHandler(BusinessException.class)
    public ProblemDetail business(BusinessException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail invalid(MethodArgumentNotValidException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "입력값 오류: " + e.getBindingResult().getFieldErrors());
    }

    /** favicon.ico 같은 없는 정적 파일 요청은 오류가 아니라 404 */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ProblemDetail notFound(org.springframework.web.servlet.resource.NoResourceFoundException e) {
        return ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    }

    /** 깨진 JSON, 모르는 값(예: 없는 영역 이름), 숫자 자리에 글자 */
    @ExceptionHandler({HttpMessageNotReadableException.class, TypeMismatchException.class})
    public ProblemDetail unreadable(Exception e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "입력 형식이 맞지 않아요");
    }

    /** DB 가 거절한 값 — 대부분 칸 길이를 넘긴 글 (고객 이름 100자 등) */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail rejected(DataIntegrityViolationException e) {
        Throwable cause = e.getMostSpecificCause();
        audit.warn("api", "저장 거절: " + cause.getMessage());
        boolean tooLong = cause instanceof SQLException s && "22001".equals(s.getSQLState());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                tooLong ? "글이 너무 길어요. 줄여서 다시 저장해 주세요" : "저장할 수 없는 값이에요. 입력을 확인해 주세요");
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail unexpected(Exception e) {
        // 지원하지 않는 방식·빠진 값·너무 큰 파일 등은 Spring 이 정한 4xx 그대로
        if (e instanceof ErrorResponse r && r.getStatusCode().is4xxClientError()) {
            HttpStatusCode s = r.getStatusCode();
            return ProblemDetail.forStatusAndDetail(s, switch (s.value()) {
                case 404 -> "없는 주소예요";
                case 405 -> "지원하지 않는 요청 방식이에요";
                case 413 -> "파일이 너무 커요";
                case 415 -> "지원하지 않는 형식이에요";
                default -> "요청이 올바르지 않아요";
            });
        }
        audit.error("api", "처리 중 예외: " + e.getMessage(), e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다.");
    }
}
