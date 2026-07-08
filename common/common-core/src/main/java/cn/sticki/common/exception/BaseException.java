package cn.sticki.common.exception;

/**
 * 微服务异常基类，继承自 RuntimeException。
 * <p>
 * 在标准异常基础上增加了错误码字段 {@link BaseException#errorCode}，
 * 便于全局异常处理器根据错误码返回对应的 HTTP 状态码。
 *
 * @author 阿杆
 * @version 1.0
 * @date 2022/11/27 16:08
 */
public class BaseException extends RuntimeException {

	/**
	 * 关于该异常的错误代码
	 * 整个异常体系的根基。
	 * 在 RuntimeException 之上唯一增加的就是 errorCode 字段
	 * ，使得异常能够携带 HTTP 状态码语义
	 */
	private int errorCode = 500;

	/**
	 * 构造一个无详细消息的异常，错误码默认为 500。
	 */
	public BaseException() {
		super();
	}

	/**
	 * 构造一个带详细消息的异常，错误码默认为 500。
	 */
	public BaseException(String message) {
		super(message);
	}

	/**
	 * 构造一个带详细消息和自定义错误码的异常。
	 *
	 * @param message 详细消息，可通过 {@link #getMessage()} 获取
	 * @param code    自定义错误码
	 */
	public BaseException(String message, Integer code) {
		super(message);
		this.errorCode = code;
	}

	/**
	 * 构造一个带详细消息、自定义错误码及原始异常的异常。
	 * <p>
	 * 注意：原始异常的详细消息不会自动合并到此异常的详细消息中。
	 *
	 * @param message 详细消息，可通过 {@link #getMessage()} 获取
	 * @param code    自定义错误码
	 * @param cause   原始异常，可通过 {@link #getCause()} 获取（允许为 null）
	 */
	public BaseException(String message, Integer code, Throwable cause) {
		super(message, cause);
		this.errorCode = code;
	}

	/**
	 * 构造一个只包装原始异常的异常，详细消息取自 <code>cause.toString()</code>，错误码默认为 500。
	 * 适用于仅作为其他异常包装器的场景。
	 *
	 * @param cause 原始异常，可通过 {@link #getCause()} 获取（允许为 null）
	 */
	public BaseException(Throwable cause) {
		super(cause);
	}

	/**
	 * 返回此异常的错误码。
	 *
	 * @return 此异常的错误码（不为null）
	 */
	public int getCode() {
		return errorCode;
	}

}
