package com.locallife.common.exception;

import com.locallife.common.api.R;
import com.locallife.common.api.ResultCode;
import com.locallife.common.security.AuditAttributes;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常 → 统一响应体。
 * <p>
 * 业务异常在 HTTP 层仍是 200，只有响应体 code 区分成功/失败；这会让「请求成功但业务失败」
 * 在审计里看起来像成功。因此每类异常处理都顺手把业务码/错误信息写进 request attribute，
 * 由 {@code AdminAuditInterceptor} 在 afterCompletion 判定 success=0。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BizException.class)
    public R<Void> biz(BizException e, HttpServletRequest request) {
        mark(request, e.getCode(), e.getMessage());
        return R.fail(e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public R<Void> valid(MethodArgumentNotValidException e, HttpServletRequest request) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getDefaultMessage()).reduce((a, b) -> a + "; " + b).orElse("param error");
        mark(request, ResultCode.PARAM_ERROR.getCode(), msg);
        return R.fail(ResultCode.PARAM_ERROR, msg);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public R<Void> notFound(NoResourceFoundException e, HttpServletRequest request) {
        mark(request, ResultCode.NOT_FOUND.getCode(), "接口不存在");
        return R.fail(ResultCode.NOT_FOUND, "接口不存在");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public R<Void> methodNotAllowed(HttpRequestMethodNotSupportedException e, HttpServletRequest request) {
        mark(request, ResultCode.METHOD_NOT_ALLOWED.getCode(), "请求方法不支持");
        return R.fail(ResultCode.METHOD_NOT_ALLOWED, "请求方法不支持");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public R<Void> unreadable(HttpMessageNotReadableException e, HttpServletRequest request) {
        mark(request, ResultCode.PARAM_ERROR.getCode(), "请求体格式不正确");
        return R.fail(ResultCode.PARAM_ERROR, "请求体格式不正确");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public R<Void> typeMismatch(MethodArgumentTypeMismatchException e, HttpServletRequest request) {
        mark(request, ResultCode.PARAM_ERROR.getCode(), "参数格式不正确");
        return R.fail(ResultCode.PARAM_ERROR, "参数格式不正确");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public R<Void> mediaType(HttpMediaTypeNotSupportedException e, HttpServletRequest request) {
        mark(request, ResultCode.PARAM_ERROR.getCode(), "Content-Type 不支持");
        return R.fail(ResultCode.PARAM_ERROR, "Content-Type 不支持");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public R<Void> missingParam(MissingServletRequestParameterException e, HttpServletRequest request) {
        mark(request, ResultCode.PARAM_ERROR.getCode(), "缺少必要参数");
        return R.fail(ResultCode.PARAM_ERROR, "缺少必要参数");
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public R<Void> dup(DuplicateKeyException e, HttpServletRequest request) {
        mark(request, ResultCode.BIZ_ERROR.getCode(), "duplicate request");
        return R.fail(ResultCode.BIZ_ERROR, "duplicate request");
    }

    @ExceptionHandler(Exception.class)
    public R<Void> other(Exception e, HttpServletRequest request) {
        log.error("unhandled", e);
        // 非业务异常对外只给通用提示，不把堆栈/内部信息写进响应体或审计表
        mark(request, ResultCode.SYSTEM_ERROR.getCode(), ResultCode.SYSTEM_ERROR.getMessage());
        return R.fail(ResultCode.SYSTEM_ERROR);
    }

    /** 记录业务失败标记；成功响应不会走到这里，所以 attribute 存在即代表失败。 */
    private static void mark(HttpServletRequest request, int code, String message) {
        request.setAttribute(AuditAttributes.BIZ_CODE, code);
        request.setAttribute(AuditAttributes.ERROR_MESSAGE, message);
    }
}
