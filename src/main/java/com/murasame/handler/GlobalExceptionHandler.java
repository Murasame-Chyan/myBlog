package com.murasame.handler;

import com.murasame.security.PermissionDeniedException;
import com.murasame.util.ReturnUtil;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.Map;

@ControllerAdvice
public class GlobalExceptionHandler {

    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(ConstraintViolationException.class)
    public Map<String, Object> handleConstraintViolation(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .findFirst()
                .map(v -> v.getMessage())
                .orElse("参数校验失败");
        return ReturnUtil.badRequest(message);
    }

    @ResponseBody
    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(PermissionDeniedException.class)
    public Map<String, Object> handlePermissionDenied(PermissionDeniedException e) {
        return ReturnUtil.forbidden(e.getMessage());
    }

    // @RequestBody + @Valid 校验失败：默认会走 Spring 的 400 响应，这里统一成 ReturnUtil 结构
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Map<String, Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        return ReturnUtil.badRequest(firstFieldMessage(ex.getBindingResult().getFieldErrors()));
    }

    // 表单/查询参数绑定失败（@ModelAttribute、@RequestParam 对象）
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(BindException.class)
    public Map<String, Object> handleBindException(BindException ex) {
        return ReturnUtil.badRequest(firstFieldMessage(ex.getBindingResult().getFieldErrors()));
    }

    // 缺少必填参数 / 上传文件
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Map<String, Object> handleMissingParameter(MissingServletRequestParameterException ex) {
        return ReturnUtil.badRequest("缺少参数：" + ex.getParameterName());
    }

    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MissingServletRequestPartException.class)
    public Map<String, Object> handleMissingPart(MissingServletRequestPartException ex) {
        return ReturnUtil.badRequest("缺少上传文件：" + ex.getRequestPartName());
    }

    // 参数类型不匹配（如 ?id=abc）
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Map<String, Object> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ReturnUtil.badRequest("参数格式不正确：" + ex.getName());
    }

    // 请求体不是合法 JSON
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Map<String, Object> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return ReturnUtil.badRequest("请求体格式错误");
    }

    private static String firstFieldMessage(java.util.List<org.springframework.validation.FieldError> errors) {
        return errors.stream()
                .findFirst()
                .map(org.springframework.validation.FieldError::getDefaultMessage)
                .orElse("参数校验失败");
    }
}
