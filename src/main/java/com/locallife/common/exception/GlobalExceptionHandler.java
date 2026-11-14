package com.locallife.common.exception;

import com.locallife.common.api.R;
import com.locallife.common.api.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BizException.class)
    public R<Void> biz(BizException e) {
        return R.fail(e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public R<Void> valid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getDefaultMessage()).reduce((a, b) -> a + "; " + b).orElse("param error");
        return R.fail(ResultCode.PARAM_ERROR, msg);
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public R<Void> dup(DuplicateKeyException e) {
        return R.fail(ResultCode.BIZ_ERROR, "duplicate request");
    }

    @ExceptionHandler(Exception.class)
    public R<Void> other(Exception e) {
        log.error("unhandled", e);
        return R.fail(ResultCode.SYSTEM_ERROR);
    }
}