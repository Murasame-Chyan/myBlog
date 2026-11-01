package com.murasame.controller;

import com.murasame.util.ReturnUtil;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.Map;

@Controller
@Tag(name="错误处理接口", description = "错误跳转")
public class MyErrorController implements ErrorController {

	@RequestMapping("/error")
	public Object handleError(HttpServletRequest request) {
		String uri = request.getRequestURI();
		if (uri.startsWith("/swagger-ui")) {   // 只放行 swagger 相关
			return "forward:" + uri;
		}
		Object statusAttr = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
		int status = statusAttr instanceof Integer ? (Integer) statusAttr : 500;
		String original = (String) request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
		boolean apiRequest = (original != null && original.startsWith("/api/")) || uri.startsWith("/api/");
		if (apiRequest) {
			String message;
			if (status == 404) {
				message = "资源未找到";
			} else if (status == 405) {
				message = "请求方法不支持";
			} else if (status == 403) {
				message = "禁止访问";
			} else if (status == 401) {
				message = "未授权";
			} else if (status == 400) {
				message = "请求参数错误";
			} else {
				message = "服务器错误";
			}
			Map<String, Object> body = ReturnUtil.custom(status, message);
			return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
		}
		// 页面请求继续走自定义 error.html
		return "error";
	}
}