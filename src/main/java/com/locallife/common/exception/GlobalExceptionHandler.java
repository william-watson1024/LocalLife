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
        return fail(request, e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public R<Void> valid(MethodArgumentNotValidException e, HttpServletRequest request) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getDefaultMessage()).reduce((a, b) -> a + "; " + b).orElse("param error");
        return fail(request, ResultCode.PARAM_ERROR.getCode(), msg);
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public R<Void> unsupported(Exception e, HttpServletRequest request) {
        if (e instanceof NoResourceFoundException) {
            return fail(request, ResultCode.NOT_FOUND.getCode(), "接口不存在");
        }
        return fail(request, ResultCode.METHOD_NOT_ALLOWED.getCode(), "请求方法不支持");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            HttpMediaTypeNotSupportedException.class, MissingServletRequestParameterException.class})
    public R<Void> badRequest(Exception e, HttpServletRequest request) {
        return fail(request, ResultCode.PARAM_ERROR.getCode(), badRequestMessage(e));
    }

    private static String badRequestMessage(Exception e) {
        if (e instanceof HttpMessageNotReadableException) {
            return "请求体格式不正确";
        }
        if (e instanceof MethodArgumentTypeMismatchException) {
            return "参数格式不正确";
        }
        if (e instanceof HttpMediaTypeNotSupportedException) {
            return "Content-Type 不支持";
        }
        return "缺少必要参数";
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public R<Void> dup(DuplicateKeyException e, HttpServletRequest request) {
        return fail(request, ResultCode.BIZ_ERROR.getCode(), "duplicate request");
    }

    @ExceptionHandler(Exception.class)
    public R<Void> other(Exception e, HttpServletRequest request) {
        log.error("unhandled", e);
        // 非业务异常对外只给通用提示，不把堆栈/内部信息写进响应体或审计表
        return fail(request, ResultCode.SYSTEM_ERROR.getCode(), ResultCode.SYSTEM_ERROR.getMessage());
    }

    private static R<Void> fail(HttpServletRequest request, int code, String message) {
        mark(request, code, message);
        return R.fail(code, message);
    }

    /** 记录业务失败标记；成功响应不会走到这里，所以 attribute 存在即代表失败。 */
    private static void mark(HttpServletRequest request, int code, String message) {
        request.setAttribute(AuditAttributes.BIZ_CODE, code);
        request.setAttribute(AuditAttributes.ERROR_MESSAGE, message);
    }
}
