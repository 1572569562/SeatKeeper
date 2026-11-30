package cn.edu.stu.seatkeeper.gateway.web;

import cn.edu.stu.seatkeeper.gateway.upstream.UpstreamException;
import cn.edu.stu.seatkeeper.model.result.Result;
import cn.edu.stu.seatkeeper.model.result.ResultUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 统一错误出口。
 *
 * <p>错误体沿用团队 {@code Result} 结构（code/message/data），HTTP 状态码按设计 E3 分层。
 */
@RestControllerAdvice
public class GatewayExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

    /**
     * @param e 网关业务错误
     * @return 对应状态码与错误体
     */
    @ExceptionHandler(GatewayException.class)
    public ResponseEntity<Result<Void>> handleGateway(GatewayException e) {
        return ResponseEntity.status(e.status()).body(ResultUtil.failure(e.code(), e.getMessage()));
    }

    /**
     * @param e 上游调用失败
     * @return 502（令牌被拒）或 503（不可用）
     */
    @ExceptionHandler(UpstreamException.class)
    public ResponseEntity<Result<Void>> handleUpstream(UpstreamException e) {
        HttpStatus status = "UPSTREAM_FORBIDDEN".equals(e.code())
            ? HttpStatus.BAD_GATEWAY
            : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).body(ResultUtil.failure(e.code(), e.getMessage()));
    }

    /**
     * @param e 缺参数
     * @return 400
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissing(MissingServletRequestParameterException e) {
        return ResponseEntity.badRequest()
            .body(ResultUtil.failure("BAD_REQUEST", "缺少必填参数：" + e.getParameterName()));
    }

    /**
     * @param e 请求体无法解析
     * @return 400
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(ResultUtil.failure("BAD_REQUEST", "请求体格式错误"));
    }

    /**
     * @param e 未预期异常
     * @return 500，不泄露内部细节
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpected(Exception e) {
        log.error("gateway_unexpected_error", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ResultUtil.failure("INTERNAL_ERROR", "网关内部错误"));
    }
}
