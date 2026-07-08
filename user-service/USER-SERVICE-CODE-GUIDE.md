# user-service 用户服务代码解读文档

> 本文档面向手机端阅读，已对 user-service 模块下所有源码进行展示与逐类详解，方便随时查阅。
> 文档按"模块结构 → 客户端模块 → 服务端模块（启动类 / 配置 / 控制器 / 服务 / 监听器 / 工具 / 实体 / Mapper / 资源 / 构建）"的顺序组织。

---

## 一、模块总览

`user-service` 是校园博客系统的用户中心服务，采用 Maven 多模块结构：

```
user-service/
├── pom.xml                  # 父 pom，仅做模块聚合
├── user-client/             # 对外暴露的 Feign 客户端 + DTO（其他服务依赖此模块调用用户服务）
│   └── pom.xml
└── user-server/             # 用户服务真正的实现（Spring Boot 应用）
    ├── Dockerfile
    ├── pom.xml
    └── src/main/
        ├── java/cn/sticki/user/
        │   ├── UserServerApplication.java   # 启动类
        │   ├── config/                      # 配置类
        │   ├── controller/                  # 控制器
        │   ├── listener/                    # MQ 消息监听器
        │   ├── mapper/                      # MyBatis-Plus Mapper
        │   ├── pojo/                        # 实体与传输对象
        │   ├── service/                     # 业务接口
        │   │   └── impl/                    # 业务实现
        │   └── utils/                       # 工具类
        └── resources/
            ├── application.yml
            ├── bootstrap.yml
            └── mapper/                      # MyBatis XML
```

设计要点：
1. **客户端 / 服务端分离**：`user-client` 只包含 Feign 接口和 DTO，供其他微服务引用；`user-server` 才包含业务实现，避免实现细节外泄。
2. **微服务生态**：基于 Spring Cloud + Nacos 注册中心 + OpenFeign 远程调用 + RabbitMQ 异步解耦 + Redis 缓存。
3. **分层严谨**：Controller → Service → Mapper，实体按用途拆分（`User`/`UserView`/`UserSafety`/`UserBasic` 等）。
4. **数据统计异步化**：博客点赞、评论、收藏等操作通过 MQ 通知用户服务更新统计数据。

---

## 二、父级 pom.xml

**文件路径**：`user-service/pom.xml

**作用**：仅作为聚合 pom，把 `user-server` 和 `user-client` 两个子模块聚合在一起，统一构建。父级是根工程 `scblogs`。

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
	<parent>
		<artifactId>scblogs</artifactId>
		<groupId>cn.sticki</groupId>
		<version>1.0.0</version>
	</parent>
	<modelVersion>4.0.0</modelVersion>

	<artifactId>user-service</artifactId>
	<packaging>pom</packaging>
	<modules>
		<module>user-server</module>
		<module>user-client</module>
	</modules>

</project>
```

**说明**：
- `<packaging>pom</packaging>` 表示此模块本身不产出 jar，只做聚合。
- `<modules>` 列出两个子模块，执行 `mvn install` 时会同时构建两个子模块。

---

# 三、user-client 模块（Feign 客户端）

此模块对外提供 Feign 接口和 DTO，其他微服务（如 blog-service、comment-service）只需引入此模块的依赖即可调用用户服务。

## 3.1 pom.xml

**文件路径**：`user-service/user-client/pom.xml`

**作用**：声明客户端依赖，包括 Feign、熔断器、common-core。

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
	<parent>
		<artifactId>user-service</artifactId>
		<groupId>cn.sticki</groupId>
		<version>1.0.0</version>
	</parent>
	<modelVersion>4.0.0</modelVersion>

	<artifactId>user-client</artifactId>

	<dependencies>
		<!--feign客户端依赖-->
		<dependency>
			<groupId>org.springframework.cloud</groupId>
			<artifactId>spring-cloud-starter-openfeign</artifactId>
		</dependency>

		<!-- feign熔断功能所需依赖 -->
		<dependency>
			<groupId>org.springframework.cloud</groupId>
			<artifactId>spring-cloud-circuitbreaker-resilience4j</artifactId>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>common-core</artifactId>
			<version>1.0.0</version>
		</dependency>
	</dependencies>
</project>
```

**说明**：
- `spring-cloud-starter-openfeign`：声明式 HTTP 客户端，通过接口+注解即可远程调用。
- `spring-cloud-circuitbreaker-resilience4j`：熔断器，当被调服务异常时走 fallback，避免雪崩。
- `common-core`：项目通用结果类 `RestResult` 所在模块。

## 3.2 UserClient.java（Feign 接口）

**文件路径**：`user-client/src/main/java/cn/sticki/user/client/UserClient.java`

**作用**：声明对外可调用的用户服务接口，对应 user-server 中的 Controller 路由。

```java
package cn.sticki.user.client;

import cn.sticki.common.result.RestResult;
import cn.sticki.user.dto.UserDTO;
import cn.sticki.user.dto.UserGeneralDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author 阿杆
 */
@Import(UserClientResolver.class)
@FeignClient(value = "user-server", fallback = UserClientResolver.class)
public interface UserClient {

	/**
	 * 获取用户公开信息
	 *
	 * @param id 用户id
	 * @return 用户信息
	 */
	@GetMapping("/user")
	RestResult<UserDTO> getByUserId(@RequestParam Integer id);

	/**
	 * 批量获取用户信息
	 *
	 * @param userIdList 用户id列表
	 * @return key为用户id，value为用户信息
	 */
	@PostMapping("/user/list")
	RestResult<Map<Integer, UserDTO>> getUserList(@RequestParam List<Integer> userIdList);

	/**
	 * 批量获取用户信息
	 *
	 * @param userIdList 用户id列表
	 * @return key为用户id，value为用户信息
	 */
	@PostMapping("/user/list")
	RestResult<Map<Integer, UserDTO>> getUserList(@RequestParam Set<Integer> userIdList);

	/**
	 * 获取用户关注列表
	 *
	 * @param userId 用户id
	 * @return 关注列表
	 */
	@GetMapping("/user/followId")
	RestResult<List<Integer>> getFollowIdList(@RequestParam Integer userId);

	/**
	 * 批量查询用户各项数据统计数据
	 *
	 * @param userIdList 用户id列表
	 * @return 批量用户统计数据
	 */
	@GetMapping("/user/general/map")
	RestResult<Map<Integer, UserGeneralDTO>> getUserGeneralList(@RequestParam List<Integer> userIdList);

}
```

**说明**：
- `@FeignClient(value = "user-server", fallback = UserClientResolver.class)`：注册一个名为 `user-server` 的 Feign 客户端，服务异常时降级到 `UserClientResolver`。
- `@Import(UserClientResolver.class)`：把降级实现类导入容器，使其可被 Feign 使用。
- 接口里的方法签名与 user-server 中 Controller 的 RequestMapping 严格对应。
- 提供了两个 `getUserList` 重载，分别支持 `List` 和 `Set` 入参，方便不同场景调用。

## 3.3 UserClientResolver.java（降级实现）

**文件路径**：`user-client/src/main/java/cn/sticki/user/client/UserClientResolver.java`

**作用**：Feign 调用失败时的兜底实现，统一返回失败结果并记录错误日志。

```java
package cn.sticki.user.client;

import cn.sticki.common.result.RestResult;
import cn.sticki.user.dto.UserDTO;
import cn.sticki.user.dto.UserGeneralDTO;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author 阿杆
 * @version 1.0
 * @date 2022/7/12 9:56
 */
@Slf4j
public class UserClientResolver implements UserClient {

	/**
	 * 获取用户公开信息
	 *
	 * @param id 用户id
	 * @return 用户信息
	 */
	@Override
	public RestResult<UserDTO> getByUserId(Integer id) {
		log.error("User 服务异常：getByUserId 请求失败");
		return RestResult.fail("request fail");
	}

	/**
	 * 批量获取用户信息
	 *
	 * @param userIdList 用户id列表
	 * @return key为用户id，value为用户信息
	 */
	@Override
	public RestResult<Map<Integer, UserDTO>> getUserList(List<Integer> userIdList) {
		log.error("User 服务异常：getUserList 请求失败");
		return RestResult.fail("request fail");
	}

	/**
	 * 批量获取用户信息
	 *
	 * @param userIdList 用户id列表
	 * @return key为用户id，value为用户信息
	 */
	@Override
	public RestResult<Map<Integer, UserDTO>> getUserList(Set<Integer> userIdList) {
		return getUserList((List<Integer>) null);
	}

	/**
	 * 获取用户关注列表
	 *
	 * @param userId 用户id
	 * @return 关注列表
	 */
	@Override
	public RestResult<List<Integer>> getFollowIdList(Integer userId) {
		log.error("User 服务异常：getFollowIdList 请求失败");
		return RestResult.fail("request fail");
	}

	/**
	 * 批量查询用户各项数据统计数据
	 *
	 * @param userIdList 用户id列表
	 * @return 批量用户统计数据
	 */
	@Override
	public RestResult<Map<Integer, UserGeneralDTO>> getUserGeneralList(List<Integer> userIdList) {
		log.error("User 服务异常：getUserGeneralList 请求失败");
		return RestResult.fail("request fail");
	}

}
```

**说明**：
- 每个方法只做两件事：打印 error 日志、返回 `RestResult.fail("request fail")`。
- 这种降级保证上游调用方不会因为 user-server 宕机而抛出异常导致级联失败，而是收到一个"失败"的业务结果。

## 3.4 UserDTO.java

**文件路径**：`user-client/src/main/java/cn/sticki/user/dto/UserDTO.java`

**作用**：对外暴露的用户公开信息 DTO（仅包含非敏感字段）。

```java
package cn.sticki.user.dto;

import lombok.Data;

import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
public class UserDTO {

	/**
	 * 用户id
	 */
	Integer id;

	/**
	 * 用户名
	 */
	String username;

	/**
	 * 用户昵称
	 */
	String nickname;

	/**
	 * 院校代码
	 */
	Integer schoolCode;

	/**
	 * 头像链接
	 */
	String avatarUrl;

	/**
	 * 注册时间
	 */
	Timestamp registerTime;

}
```

**说明**：使用 Lombok `@Data` 自动生成 getter/setter；不包含密码、邮箱、手机号等敏感字段，安全地对外提供用户公开信息。

## 3.5 UserGeneralDTO.java

**文件路径**：`user-client/src/main/java/cn/sticki/user/dto/UserGeneralDTO.java`

**作用**：对外暴露的用户创作统计 DTO（点赞数、粉丝数、博客数等）。

```java
package cn.sticki.user.dto;

import lombok.Data;

/**
 * @author durancer
 */
@Data
public class UserGeneralDTO {

	/**
	 * id
	 */
	Integer id;

	/**
	 * 用户id
	 */
	Integer userId;

	/**
	 * 累计点赞数
	 */
	Integer likeNum;

	/**
	 * 粉丝数
	 */
	Integer fansNum;

	/**
	 * 评论数
	 */
	Integer commentNum;

	/**
	 * 收藏数
	 */
	Integer collectNum;

	/**
	 * 访问数
	 */
	Integer viewNum;

	/**
	 * 博客数
	 */
	Integer blogNum;

	/**
	 * 作者周排行
	 */
	Double weekRank;

	/**
	 * 作者总排行
	 */
	Double totalRank;

}
```

**说明**：与 user-server 内部使用的 `UserGeneral` 字段对应，但独立成 DTO 避免暴露内部实体；周排行/总排行为 `Double` 类型（与服务端 `Integer` 略有差异，使用时需注意类型兼容）。

---

# 四、user-server 模块（服务端实现）

## 4.1 启动类 UserServerApplication.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/UserServerApplication.java`

**作用**：Spring Boot 启动入口，集中开启各类能力。

```java
package cn.sticki.user;

import cn.sticki.common.redis.autoconfig.EnableRedisSerialize;
import cn.sticki.common.tool.mybatisconfig.EnableMybatisPlusIPage;
import cn.sticki.common.web.advice.EnableDefaultExceptionAdvice;
import cn.sticki.common.web.advice.EnableDefaultResponseAdvice;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * @author 阿杆
 */
@SuppressWarnings("AlibabaCommentsMustBeJavadocFormat")
@SpringBootApplication
@EnableAsync // 开启异步控制
@EnableFeignClients(basePackages = {"cn.sticki.resource.client", "cn.sticki.blog.client"}) // 开启feign
@EnableMybatisPlusIPage // 开启mybatis分页助手
@EnableRedisSerialize // 开启RedisTemplate序列化配置
@EnableScheduling // 开启定时任务
@EnableDefaultExceptionAdvice // 注入默认异常处理器
@EnableDefaultResponseAdvice // 注入默认包装器
public class UserServerApplication {

	public static void main(String[] args) {
		SpringApplication.run(UserServerApplication.class, args);
	}

}
```

**说明**：
- `@SpringBootApplication`：标准 Spring Boot 启动注解。
- `@EnableAsync`：开启异步方法支持（`@Async` 方法生效）。
- `@EnableFeignClients(basePackages = {...})`：扫描 resource、blog 客户端包，注入 Feign 代理。
- `@EnableMybatisPlusIPage`：项目自定义注解，开启 MyBatis-Plus 分页插件。
- `@EnableRedisSerialize`：开启 RedisTemplate 自定义序列化（通常是 JSON 序列化）。
- `@EnableScheduling`：开启定时任务，配合 `@Scheduled` 使用。
- `@EnableDefaultExceptionAdvice` / `@EnableDefaultResponseAdvice`：注入全局异常处理和统一响应包装。

## 4.2 配置类

### 4.2.1 JwtConfig.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/config/JwtConfig.java`

**作用**：读取 `security.jwt.*` 配置项到静态变量，供 JwtUtils 使用。

```java
package cn.sticki.user.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * @author 阿杆
 */
@Configuration
@ConfigurationProperties(prefix = "security.jwt")
public class JwtConfig {

	/**
	 * 密钥KEY
	 */
	public static String key;

	/**
	 * 发放者
	 */
	public static String issuer;

	/**
	 * 过期时间
	 */
	public static Integer expiration;

	/**
	 * 不需要认证的接口
	 */
	public static String matchers;

	/**
	 * http头token名
	 */
	public static String headerName;

	public void setKey(String secret) {
		JwtConfig.key = secret;
	}

	public void setIssuer(String tokenHeader) {
		JwtConfig.issuer = tokenHeader;
	}

	public void setExpiration(Integer expiration) {
		JwtConfig.expiration = expiration;
	}

	public void setMatchers(String matchers) {
		JwtConfig.matchers = matchers;
	}

	public void setHeaderName(String headerName) {
		JwtConfig.headerName = headerName;
	}

}
```

**说明**：
- 通过 `@ConfigurationProperties(prefix = "security.jwt")` 让 Spring 自动把 yml 中 `security.jwt.key`、`security.jwt.issuer` 等配置项注入到对应 setter。
- setter 内部把值赋给 `static` 字段，使得其他类可以通过 `JwtConfig.key` 这种静态方式访问，避免每次注入。
- 注意：使用 static 字段接收配置是一种"取巧"做法，会在单元测试场景下存在状态残留问题。

### 4.2.2 SecurityConfig.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/config/SecurityConfig.java`

**作用**：注册密码编码器 Bean。

```java
package cn.sticki.user.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * @author 阿杆
 */
@Configuration
public class SecurityConfig {

	@Bean
	public PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

}
```

**说明**：
- `BCryptPasswordEncoder` 是 Spring Security 推荐的密码哈希算法，每次加密都会生成不同的盐，无法通过彩虹表反推。
- 注册为 Bean 后，可以在 Service 中通过 `@Resource PasswordEncoder encoder` 注入使用，调用 `encoder.encode(rawPassword)` 加密、`encoder.matches(rawPassword, encodedPassword)` 校验。

### 4.2.3 UserConfig.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/config/UserConfig.java`

**作用**：读取 `user.*` 配置项，目前只有默认头像文件名。

```java
package cn.sticki.user.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * @author 阿杆
 */
@Configuration
@ConfigurationProperties("user")
public class UserConfig {

	public static String DefaultAvatar;

	public void setDefaultAvatar(String defaultAvatar) {
		DefaultAvatar = defaultAvatar;
	}

}
```

**说明**：对应 `application.yml` 中的 `user.default-avatar: default_avatar.jpg`，注册新用户时填充默认头像字段。

### 4.2.4 UserGeneralScheduleTask.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/config/UserGeneralScheduleTask.java`

**作用**：定时任务，每天凌晨 2 点核对并补全 `user_general` 统计表。

```java
package cn.sticki.user.config;

import cn.sticki.blog.client.BlogClient;
import cn.sticki.blog.dto.BlogGeneralDTO;
import cn.sticki.user.mapper.UserGeneralMapper;
import cn.sticki.user.pojo.UserGeneral;
import cn.sticki.user.pojo.UserView;
import cn.sticki.user.service.UserService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * @author durance
 */
@Slf4j
@Configuration
public class UserGeneralScheduleTask {

	@Resource
	private UserService userService;

	@Resource
	private BlogClient blogClient;

	@Resource
	private UserGeneralMapper userGeneralMapper;

	/**
	 * 新增和计算核对 用户统计表 各项数据，每日凌晨2：00执行
	 */
	@Scheduled(cron = "0 0 2 * * ?")
	private void checkUserGeneralData() {
		log.info("执行定时任务检查user_general表数据");
		// 获取全部用户信息，进行统计
		List<UserGeneral> userGeneralList = userGeneralMapper.selectList(null);
		// 1.检查 user_general 表是否遗漏用户
		Set<Integer> userIdSet = new HashSet<>();
		// 将 general表中已有的用户id存入
		for (UserGeneral user : userGeneralList) {
			userIdSet.add(user.getUserId());
		}
		List<UserView> userList = userService.list();
		List<Integer> addUserList = new ArrayList<>();
		for (UserView userView : userList) {
			// 如果能够存入 set集合，说明此用户id并未在 general表中，则存入此项id
			if (userIdSet.add(userView.getId())) {
				addUserList.add(userView.getId());
			}
		}
		// 如果有未存入的用户，统一添加统计表数据
		if (addUserList.size() != 0) {
			userGeneralMapper.insertAllUser(addUserList.toArray(new Integer[0]));
		}
		// 2.检查表中各项数据正确性
		Integer[] userAllIds = new Integer[userList.size()];
		for (int i = 0; i < userAllIds.length; i++) {
			// 存入所有用户的 id
			userAllIds[i] = userList.get(i).getId();
		}
		// 进行查询每个用户发布的博客各项数据信息
		List<BlogGeneralDTO> userBlogData = blogClient.getBlogUserGeneral(userAllIds).getData();
		for (BlogGeneralDTO blogGeneralDTO : userBlogData) {
			UserGeneral userGeneral = new UserGeneral();
			BeanUtils.copyProperties(blogGeneralDTO, userGeneral);
			// 更新数据
			userGeneralMapper.update(userGeneral, new LambdaQueryWrapper<UserGeneral>().eq(UserGeneral::getUserId, blogGeneralDTO.getUserId()));
		}

	}

}
```

**说明**：
- `@Scheduled(cron = "0 0 2 * * ?")`：cron 表达式，每天 02:00:00 执行一次。
- 第一步：比对所有用户和 `user_general` 表中已有的记录，缺失的批量插入。
- 第二步：通过 `BlogClient` 远程查询每个用户博客维度的统计数据，回写到 `user_general`。
- 这是统计数据的"对账机制"，防止 MQ 消息丢失导致的数据偏差。

## 4.3 控制器层（Controller）

### 4.3.1 FollowController.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/controller/FollowController.java`

**作用**：用户关注 / 粉丝列表相关接口。

```java
package cn.sticki.user.controller;

import cn.sticki.common.exception.BusinessException;
import cn.sticki.common.web.auth.AuthHelper;
import cn.sticki.user.pojo.FansViewListVO;
import cn.sticki.user.pojo.FollowViewListVO;
import cn.sticki.user.service.UserFollowService;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 用户关注接口
 *
 * @author 阿杆
 */
@Slf4j
@RestController
@RequestMapping("/user")
@Validated
public class FollowController {

	/**
	 * 默认每页20条
	 */
	private final int pageSize = 20;

	@Resource
	private UserFollowService userFollowService;

	/**
	 * 获取关注列表
	 *
	 * @param page 当前页
	 * @return 关注列表数据
	 */
	@GetMapping("/follow")
	public FollowViewListVO getFollowList(@RequestParam(defaultValue = "1") int page, Integer userId) {
		if (userId == null) {
			userId = AuthHelper.getCurrentUserId();
			if (userId == null) {
				throw new BusinessException("参数异常");
			}
		}
		return userFollowService.getFollowList(userId, page, pageSize);
	}

	/**
	 * 获取粉丝列表
	 *
	 * @param page 当前页
	 * @return 粉丝列表数据
	 */
	@GetMapping("/fans")
	public FansViewListVO getFansList(@RequestParam(defaultValue = "1") int page, Integer userId) {
		if (userId == null) {
			userId = AuthHelper.getCurrentUserId();
			if (userId == null) {
				throw new BusinessException("参数异常");
			}
		}
		return userFollowService.getFansList(userId, page, pageSize);
	}

	/**
	 * 关注其他用户
	 *
	 * @param followId 被关注的用户id
	 * @return 关注状态，若成功则为true，取关则为false
	 */
	@PostMapping("/follow")
	public Boolean doFollow(@NotNull Integer followId) {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		return userFollowService.follow(id, followId);
	}

	/**
	 * 获取关注列表id
	 */
	@GetMapping("/followId")
	public List<Integer> getFollowIdList(@NotNull Integer userId) {
		return userFollowService.getFollowIdList(userId);
	}

}
```

**说明**：
- 路径前缀 `/user`，与 UserController 共用，通过子路径区分。
- `AuthHelper.getCurrentUserId()` 从当前请求上下文获取登录用户 id（由网关或拦截器注入）。
- `AuthHelper.getCurrentUserIdOrExit()`：未登录直接抛出异常退出。
- 关注接口采用"toggle"语义：已关注则取关，未关注则关注。
- 列表分页固定为 20 条/页。

### 4.3.2 LoginController.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/controller/LoginController.java`

**作用**：用户登录接口。

```java
package cn.sticki.user.controller;

import cn.sticki.common.exception.BusinessException;
import cn.sticki.user.config.JwtConfig;
import cn.sticki.user.pojo.UserLoginBO;
import cn.sticki.user.service.LoginService;
import cn.sticki.user.utils.JwtUtils;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录相关接口
 *
 * @author 阿杆
 */
@Slf4j
@RestController
@RequestMapping("/login")
@Validated
public class LoginController {

	@Resource
	private LoginService loginService;

	@Resource
	private HttpServletResponse response;

	/**
	 * 用户登录
	 *
	 * @param username 账号
	 * @param password 密码
	 */
	@PostMapping("/login")
	public UserLoginBO loginHandle(@NotNull String username, @NotNull String password) {
		UserLoginBO user = loginService.login(username, password);
		if (user == null) {
			throw new BusinessException("用户名或密码错误");
		}
		response.setHeader(JwtConfig.headerName, JwtUtils.createToken("id", user.getId()));
		response.setHeader("Access-Control-Expose-Headers", JwtConfig.headerName);
		// 院校代码放到cookie去
		Cookie cookie = new Cookie("schoolCode", user.getSchoolCode().toString());
		cookie.setMaxAge(3600 * 7);
		response.addCookie(cookie);
		return user;
	}

}
```

**说明**：
- 登录成功后，将 JWT token 放入响应头（header 名来自 `JwtConfig.headerName`）。
- `Access-Control-Expose-Headers` 让前端跨域时能读取到自定义 header。
- 院校代码放入 Cookie，方便前端读取展示。
- Cookie 有效期 7 小时（3600 * 7 秒）。
- 登录失败抛出 `BusinessException`，由全局异常处理器统一返回错误。

### 4.3.3 RegisterController.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/controller/RegisterController.java`

**作用**：用户注册相关接口（发送验证码、注册）。

```java
package cn.sticki.user.controller;

import cn.sticki.common.result.RestResult;
import cn.sticki.user.pojo.UserRegisterBO;
import cn.sticki.user.service.RegisterService;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 注册相关接口
 *
 * @author 阿杆
 */
@Slf4j
@RestController
@RequestMapping("/register")
@Validated
public class RegisterController {

	@Resource
	private RegisterService registerService;

	/**
	 * 发送邮箱验证码请求
	 * 60s内重复请求无效
	 *
	 * @param mail 邮箱
	 */
	@PostMapping("/send-mail-verify")
	public RestResult<Object> sendMailVerify(@NotNull String mail) {
		log.debug("mail->{}", mail);
		return registerService.sendMailVerify(mail);
	}

	/**
	 * 注册账号，必须有正确的验证码才能注册成功
	 */
	@PostMapping("/register")
	public RestResult<Object> register(@Validated UserRegisterBO userRegisterBO) {
		return registerService.register(userRegisterBO);
	}

}
```

**说明**：
- `/register/send-mail-verify`：发送邮箱验证码，60s 内重复请求会被服务层拒绝。
- `/register/register`：注册账号，`@Validated` 触发 `UserRegisterBO` 上的字段校验注解。

### 4.3.4 UserController.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/controller/UserController.java`

**作用**：用户信息相关接口（公开信息、批量查询、修改资料、修改密码、删除用户等）。

```java
package cn.sticki.user.controller;

import cn.sticki.common.result.RestResult;
import cn.sticki.common.web.anno.RequestLimit;
import cn.sticki.common.web.auth.AuthHelper;
import cn.sticki.resource.type.FileType;
import cn.sticki.resource.utils.FileUtils;
import cn.sticki.user.pojo.User;
import cn.sticki.user.pojo.UserGeneral;
import cn.sticki.user.pojo.UserView;
import cn.sticki.user.service.UserService;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 用户信息相关接口
 *
 * @author 阿杆
 */
@Slf4j
@RestController
@RequestMapping("/user")
@Validated
public class UserController {

	@Resource
	private UserService userService;

	/**
	 * 获取公开信息
	 *
	 * @param id 用户名id
	 */
	@GetMapping
	@RequestLimit
	public User getByUserId(Integer id) {
		Integer getId = null;
		Integer userId = AuthHelper.getCurrentUserId();
		if (id == null && userId != null) {
			getId = userId;
		} else if (id != null) {
			getId = id;
		}
		return userService.getById(getId);
	}

	/**
	 * 批量获取用户信息
	 */
	@PostMapping("/list")
	public Map<Integer, UserView> getUserList(@RequestParam List<Integer> userIdList) {
		return userService.getUserListMap(new HashSet<>(userIdList));
	}

	/**
	 * 查询用户创作数据
	 *
	 * @param userId 用户id
	 * @return 批量用户统计数据
	 */
	@GetMapping("/general")
	public UserGeneral getUserGeneral(@RequestParam Integer userId) {
		return userService.getUserGeneral(userId);
	}

	/**
	 * 批量查询用户各项数据统计
	 *
	 * @param userIdList 用户id列表
	 * @return 批量用户统计数据
	 */
	@GetMapping("/general/map")
	public Map<Integer, UserGeneral> getUserGeneralList(@RequestParam List<Integer> userIdList) {
		return userService.getUserGeneralListMap(userIdList);
	}

	/**
	 * 修改昵称
	 *
	 * @param nickname 昵称
	 */
	@PutMapping("/nickname")
	public RestResult<Object> updateNickname(@NotNull String nickname) {
		Integer userId = AuthHelper.getCurrentUserIdOrExit();
		if (userService.updateNickname(userId, nickname)) {
			return RestResult.ok();
		}
		return RestResult.fail();
	}

	/**
	 * 修改头像
	 *
	 * @param avatarFile 文件流
	 */
	@PutMapping("/avatar")
	public RestResult<String> updateAvatar(@NotNull MultipartFile avatarFile) {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		log.debug("updateAvatar,fileSize->{}", avatarFile.getSize());
		// 检查文件，小于1Mib ,仅支持JPEG和PNG
		FileUtils.checkFile(avatarFile, 1024 * 1024L, FileType.JPEG, FileType.PNG);
		String avatar = userService.updateAvatar(id, avatarFile);
		if (avatar != null) {
			return RestResult.ok(avatar);
		} else {
			return RestResult.fail("上传失败");
		}
	}

	/**
	 * 修改密码
	 *
	 * @param oldPassword 旧密码
	 * @param newPassword 新密码
	 */
	@PutMapping("/password")
	public RestResult<Object> updatePassword(@NotNull String oldPassword, @NotNull String newPassword) {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		if (userService.checkPassword(id, oldPassword)) {
			boolean result = userService.updatePasswordById(id, newPassword);
			return RestResult.ok(result);
		}
		return RestResult.fail("修改失败");
	}

	/**
	 * 更新用户院校代码
	 *
	 * @param code 院校代码
	 */
	@PutMapping("/school/code")
	public Boolean updateSchoolCode(@NotNull Integer code) {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		return userService.updateSchoolCode(id, code);
	}

	/**
	 * 修改邮箱
	 *
	 * @param mail       新邮箱
	 * @param mailVerify 邮箱验证码
	 */
	@PutMapping("/mail")
	public RestResult<Object> updateMail(@NotNull String mail, @NotNull String mailVerify) {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		if (userService.checkMailVerify(id, mailVerify)) {
			boolean result = userService.updateMail(id, mail);
			return RestResult.ok(result);
		}
		return RestResult.fail("修改失败");
	}

	/**
	 * 发送邮箱验证码
	 */
	@PostMapping("/mail/send-mail-verify")
	public Boolean sendMailVerifyForUpdateMail() {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		return userService.sendMailVerify(id);
	}

	/**
	 * 删除用户
	 */
	@DeleteMapping("/user")
	public RestResult<Object> delete(@NotNull String password) {
		Integer id = AuthHelper.getCurrentUserIdOrExit();
		if (!userService.checkPassword(id, password)) {
			return new RestResult<>(false, "密码错误");
		} else {
			return new RestResult<>(userService.removeById(id));
		}
	}

}
```

**说明**：
- `@RequestLimit`：自定义注解，限制接口访问频率，防止恶意刷接口。
- `getByUserId`：如果未传 id 则取当前登录用户，支持"看自己"和"看他人"两种语义。
- `updateAvatar`：限制文件 ≤ 1MB，仅支持 JPEG/PNG；通过 `ResourceClient` 上传到资源服务。
- `updatePassword`：先校验旧密码，再更新新密码。
- `updateMail`：修改邮箱需先发送验证码并校验，确保邮箱归属。
- `delete`：注销账号需要二次密码确认。

## 4.4 监听器层（MQ Listener）

### 4.4.1 BlogListener.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/listener/BlogListener.java`

**作用**：监听博客相关 MQ 消息，更新用户统计表（访问、点赞、收藏、发布数）。

```java
package cn.sticki.user.listener;

import cn.sticki.blog.sdk.BlogOperateDTO;
import cn.sticki.user.mapper.UserGeneralMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.ExchangeTypes;
import org.springframework.amqp.rabbit.annotation.Exchange;
import org.springframework.amqp.rabbit.annotation.Queue;
import org.springframework.amqp.rabbit.annotation.QueueBinding;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import static cn.sticki.blog.sdk.BlogMqConstants.*;

/**
 * @author durance
 * @version 1.0
 * @date 2022/10/5 14:20
 */
@Slf4j
@Component
public class BlogListener {

	public static final String USER_SEE_QUEUE = "user.operate.see";

	public static final String USER_COLLECT_QUEUE = "user.operate.collect";

	public static final String USER_COLLECT_QUEUE_CANCEL = "user.operate.collect.cancel";

	public static final String USER_LIKE_QUEUE = "user.operate.like";

	public static final String USER_LIKE_QUEUE_CANCEL = "user.operate.like.cancel";

	public static final String USER_PUBLISH_QUEUE = "user.operate.publish";

	public static final String USER_PUBLISH_QUEUE_CANCEL = "user.operate.publish.cancel";

	@Resource
	private UserGeneralMapper userGeneralMapper;

	/**
	 * 用户访问博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_SEE_QUEUE),
			key = BLOG_OPERATE_READ_KEY
	))
	public void seeAddUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 访问加1", blogOperateDTO.getAuthorId());
		// 增加 统计表 用户访问数据
		userGeneralMapper.updateViewNumByUserId(blogOperateDTO.getAuthorId());
	}

	/**
	 * 用户收藏博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_COLLECT_QUEUE),
			key = BLOG_OPERATE_COLLECT_KEY
	))
	public void collectAddUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 收藏加1", blogOperateDTO.getBlogId());
		userGeneralMapper.updateCollectNumByUserId(blogOperateDTO.getAuthorId(), 1);
	}

	/**
	 * 用户取消收藏博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_COLLECT_QUEUE_CANCEL),
			key = BLOG_OPERATE_COLLECT_CANCEL_KEY
	))
	public void collectReduceUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 收藏加-1", blogOperateDTO.getBlogId());
		userGeneralMapper.updateCollectNumByUserId(blogOperateDTO.getAuthorId(), -1);
	}

	/**
	 * 用户点赞博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_LIKE_QUEUE),
			key = BLOG_OPERATE_LIKE_KEY
	))
	public void likeAddUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 点赞加1", blogOperateDTO.getBlogId());
		userGeneralMapper.updateLikeNumByUserId(blogOperateDTO.getAuthorId(), 1);
	}

	/**
	 * 用户取消点赞博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_LIKE_QUEUE_CANCEL),
			key = BLOG_OPERATE_LIKE_CANCEL_KEY
	))
	public void likeReduceUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 点赞加1", blogOperateDTO.getBlogId());
		userGeneralMapper.updateLikeNumByUserId(blogOperateDTO.getAuthorId(), -1);
	}

	/**
	 * 用户发布博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_PUBLISH_QUEUE),
			key = BLOG_INSERT_KEY
	))
	public void publishAddUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 发布博客数加1", blogOperateDTO.getAuthorId());
		userGeneralMapper.updateBlogNumByUserId(blogOperateDTO.getAuthorId(), 1);
	}

	/**
	 * 用户删除博客
	 *
	 * @param blogOperateDTO 用户操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_PUBLISH_QUEUE_CANCEL),
			key = BLOG_INSERT_KEY
	))
	public void publishReduceUserGeneral(BlogOperateDTO blogOperateDTO) {
		log.debug("用户 {} 删除博客数 -1", blogOperateDTO.getAuthorId());
		userGeneralMapper.updateBlogNumByUserId(blogOperateDTO.getAuthorId(), -1);
	}

}
```

**说明**：
- 使用 RabbitMQ 的 topic 交换机，通过 routing key 区分操作类型。
- 每个操作绑定独立的队列，避免消息串扰。
- 增减操作通过传递 +1/-1 参数复用同一个 mapper 方法。
- 注：`publishReduceUserGeneral` 监听的 routing key 是 `BLOG_INSERT_KEY`（疑似是 bug，应该用删除相关的 key），实际部署需注意。

### 4.4.2 CommentListener.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/listener/CommentListener.java`

**作用**：监听评论增删消息，更新用户评论数统计。

```java
package cn.sticki.user.listener;

import cn.sticki.comment.sdk.CommentDTO;
import cn.sticki.user.mapper.UserGeneralMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.ExchangeTypes;
import org.springframework.amqp.rabbit.annotation.Exchange;
import org.springframework.amqp.rabbit.annotation.Queue;
import org.springframework.amqp.rabbit.annotation.QueueBinding;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import static cn.sticki.blog.sdk.BlogMqConstants.BLOG_TOPIC_EXCHANGE;
import static cn.sticki.comment.sdk.MqConstants.BLOG_COMMENT_DECREASE_KEY;
import static cn.sticki.comment.sdk.MqConstants.BLOG_COMMENT_INCREASE_KEY;

/**
 * @author durance
 * @version 1.0
 * @date 2022/10/5 14:20
 */
@Slf4j
@Component
public class CommentListener {

	public static final String USER_COMMENT_QUEUE = "user.operate.comment";

	public static final String USER_COMMENT_QUEUE_CANCEL = "user.operate.comment.cancel";

	@Resource
	private UserGeneralMapper userGeneralMapper;

	/**
	 * 用户评论博客
	 *
	 * @param commentDTO 评论操作操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_COMMENT_QUEUE),
			key = BLOG_COMMENT_INCREASE_KEY
	))
	public void commentAddUserGeneral(CommentDTO commentDTO) {
		log.debug("用户 {} 评论加1", commentDTO.getAuthorId());
		userGeneralMapper.updateCommentNumByUserId(commentDTO.getAuthorId(), 1);

	}

	/**
	 * 用户删除评论
	 *
	 * @param commentDTO 评论操作操作消息
	 */
	@RabbitListener(bindings = @QueueBinding(
			exchange = @Exchange(name = BLOG_TOPIC_EXCHANGE, type = ExchangeTypes.TOPIC),
			value = @Queue(name = USER_COMMENT_QUEUE_CANCEL),
			key = BLOG_COMMENT_DECREASE_KEY
	))
	public void commentreduceUserGeneral(CommentDTO commentDTO) {
		log.debug("用户 {} 评论 -1", commentDTO.getAuthorId());
		userGeneralMapper.updateCommentNumByUserId(commentDTO.getAuthorId(), -1);

	}

}
```

**说明**：评论新增/删除通过 `BLOG_COMMENT_INCREASE_KEY` / `BLOG_COMMENT_DECREASE_KEY` 区分，统一调用 `updateCommentNumByUserId` 传 +1/-1。

## 4.5 工具类

### 4.5.1 JwtUtils.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/utils/JwtUtils.java`

**作用**：JWT 令牌的生成、校验、解析工具。

```java
package cn.sticki.user.utils;

import cn.hutool.json.JSONObject;
import cn.hutool.jwt.JWT;
import cn.hutool.jwt.JWTValidator;
import cn.hutool.jwt.signers.JWTSignerUtil;
import cn.sticki.user.config.JwtConfig;
import lombok.extern.slf4j.Slf4j;

import java.util.Date;

/**
 * @author 阿杆
 */
@Slf4j
public class JwtUtils {

	/**
	 * 生成jwtToken，有效时间默认为 1天
	 *
	 * @param o 内容
	 * @return token
	 */
	public static String createToken(Object o) {
		return createToken("data", o, JwtConfig.expiration);
	}

	public static String createToken(String name, Object o) {
		return createToken(name, o, JwtConfig.expiration);
	}

	/**
	 * 生成token
	 *
	 * @param name      名称
	 * @param data      payload 内容
	 * @param validTime 有效时间，单位->秒
	 * @return token
	 */
	public static String createToken(String name, Object data, long validTime) {
		JWT token = JWT.create();
		token.setPayload(name, data);
		// 设置密钥
		token.setSigner(JWTSignerUtil.hs512(JwtConfig.key.getBytes()));
		// 设置失效时间和密钥、设置签发时间和签发人
		Date date = new Date(System.currentTimeMillis() + (validTime * 1000L));
		token.setIssuer(JwtConfig.issuer).setExpiresAt(date);
		return token.sign();
	}

	/**
	 * 验证签名是否正确，以及是否过期
	 */
	@SuppressWarnings("BooleanMethodIsAlwaysInverted")
	public static boolean validate(String token) {
		try {
			// 验证签名是否正确
			JWTValidator.of(token).validateAlgorithm(JWTSignerUtil.hs512(JwtConfig.key.getBytes()));
			// if (!JWT.of(token).setKey(JwtConfig.key.getBytes()).validate(0)) return false;
			// 验证时间是否正常
			JWTValidator.of(token).validateDate();
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * 解析data数据，若数据类型不一致，则会解析出属性为null，但对象不会为null
	 *
	 * @param jwt 要被解析的jwt
	 * @param clz 解析成的类型
	 * @param <T> 类型
	 * @return clz类型对象
	 */
	public static <T> T parse(String jwt, Class<T> clz) {
		JSONObject data = (JSONObject) JWT.of(jwt).getPayload("data");
		return data.toBean(clz);
	}

	public static <T> T validateAndParse(String token, Class<T> clz) {
		if (!validate(token)) {
			return null;
		}
		return parse(token, clz);
	}

	public static JWT validateAndParse(String token) {
		if (!validate(token)) {
			return null;
		}
		return JWT.of(token);
	}

}
```

**说明**：
- 基于 Hutool 的 JWT 工具实现，签名算法 HS512。
- `createToken`：设置 payload、签名、签发人、过期时间。
- `validate`：先校验签名，再校验时间是否过期。
- `parse`：从 payload 的 `data` 字段反序列化为指定类型。
- `validateAndParse`：组合方法，校验失败返回 null。

### 4.5.2 RedisConstants.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/utils/RedisConstants.java`

**作用**：定义 Redis Key 前缀和 TTL（过期时间）常量。

```java
package cn.sticki.user.utils;

/**
 * @author 阿杆
 * @version 1.0
 * @date 2022/6/16 10:44
 */
public class RedisConstants {

	public static final String REGISTER_MAIL_CODE_KEY = "user:register:mailCode:";

	public static final Long REGISTER_MAIL_CODE_TTL = 300L;

	public static final String USER_SERVICE_MAIL_CODE_KEY = "user:userService:mailCode:";

	public static final Long USER_SERVICE_MAIL_CODE_TTL = 300L;

	public static final String USER_SERVICE_INFO_KEY = "user:userService:info:";

	public static final Long USER_SERVICE_INFO_TTL = 30 * 60L;

}
```

**说明**：
- `REGISTER_MAIL_CODE_KEY`：注册时邮箱验证码的 key 前缀，TTL 5 分钟（300 秒）。
- `USER_SERVICE_MAIL_CODE_KEY`：用户修改资料时邮箱验证码的 key 前缀，TTL 5 分钟。
- `USER_SERVICE_INFO_KEY`：用户信息缓存的 key 前缀，TTL 30 分钟。
- 使用统一的 key 前缀规范，方便排查和批量清理。

## 4.6 实体类（POJO）

### 4.6.1 User.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/User.java`

**作用**：用户主表实体，对应 `user` 表。

```java
package cn.sticki.user.pojo;

import com.baomidou.mybatisplus.annotation.TableId;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class User implements Serializable {

	/**
	 * 用户id
	 */
	@TableId
	Integer id;

	/**
	 * 用户名
	 */
	String username;

	/**
	 * 用户昵称
	 */
	String nickname;

	/**
	 * 院校代码
	 */
	Integer schoolCode;

	/**
	 * 头像链接
	 */
	String avatarUrl;

	/**
	 * 注册时间
	 */
	Timestamp registerTime;

	/**
	 * 是否已经删除，0未删除，1已删除
	 */
	Integer deleted;

}
```

**说明**：
- `@TableId` 标记主键字段。
- `deleted` 字段配合逻辑删除（MyBatis-Plus 逻辑删除字段约定）。
- 实现 `Serializable` 以支持 Redis 缓存序列化。

### 4.6.2 UserView.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserView.java`

**作用**：用户视图实体，对应数据库视图 `user_view`（仅包含未删除用户）。

```java
package cn.sticki.user.pojo;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * @author 阿杆
 */
@TableName("user_view")
public class UserView extends User {

}
```

**说明**：
- `@TableName("user_view")` 指定表名为视图 `user_view`，该视图在数据库层面已过滤掉 `deleted=1` 的记录。
- 继承 `User`，字段相同，但在查询时无需再带 `deleted=0` 条件。

### 4.6.3 UserSafety.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserSafety.java`

**作用**：用户安全信息表，存储账号密码、邮箱、手机号等敏感信息。

```java
package cn.sticki.user.pojo;

import com.baomidou.mybatisplus.annotation.TableId;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author 阿杆
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class UserSafety {

	/**
	 * 用户id
	 */
	@TableId
	Integer userId;

	/**
	 * 用户名
	 */
	String username;

	/**
	 * 密码
	 */
	String password;

	/**
	 * 邮箱
	 */
	String mail;

	/**
	 * 手机号
	 */
	String mobile;

	/**
	 * 是否已经删除，0未删除，1已删除
	 */
	Integer deleted;

}
```

**说明**：主键为 `userId`（与用户表 id 对应）；密码字段存储的是 BCrypt 加密后的哈希值。

### 4.6.4 UserBasic.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserBasic.java`

**作用**：用户基本信息表（真实姓名、生日、性别、城市等）。

```java
package cn.sticki.user.pojo;

import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
public class UserBasic {

	/**
	 * 用户名
	 */
	@TableId
	String username;

	/**
	 * 真实姓名
	 */
	String realname;

	/**
	 * 生日时间戳
	 */
	Timestamp birthday;

	/**
	 * 个人简介
	 */
	String intro;

	/**
	 * 性别
	 */
	String gender;

	/**
	 * 城市id
	 */
	Integer cityId;

	/**
	 * 省份id
	 */
	Integer provinceId;

	/**
	 * 信息修改时间
	 */
	Timestamp modifiedTime;

	/**
	 * 昵称修改时间
	 */
	Timestamp nameModifyTime;

	/**
	 * 开始工作的时间
	 */
	Timestamp startWorkTime;

	/**
	 * 是否已经删除，0未删除，1已删除
	 */
	Integer deleted;

}
```

**说明**：主键是 `username` 而非数字 id，包含个人简介、地区、工作起始时间等扩展资料。

### 4.6.5 UserEducation.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserEducation.java`

**作用**：用户教育经历表（学校、专业、学位、入学/毕业时间等）。

```java
package cn.sticki.user.pojo;

import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
public class UserEducation {

	/**
	 * 用户名
	 */
	@TableId
	String username;

	/**
	 * 创建时间
	 */
	Timestamp createTime;

	/**
	 * 学校名称
	 */
	String school;

	/**
	 * 学校id
	 */
	Integer schoolId;

	/**
	 * 专业
	 */
	String profession;

	/**
	 * 学位程度
	 */
	String degree;

	/**
	 * 入学时间
	 */
	Timestamp startTime;

	/**
	 * 毕业时间
	 */
	Timestamp endTime;

	/**
	 * 图片链接
	 */
	String auditImgUrl;

	/**
	 * 安全审核状态
	 */
	String safetyAuditStatus;

	/**
	 * 状态码
	 */
	String status;

	/**
	 * 更新时间
	 */
	Timestamp modifiedTime;

	/**
	 * 是否已经删除，0未删除，1已删除
	 */
	Integer deleted;

}
```

**说明**：包含教育经历的审核相关字段（`auditImgUrl`、`safetyAuditStatus`、`status`），支持用户上传学历证明图片审核流程。

### 4.6.6 UserFollow.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserFollow.java`

**作用**：用户关注关系表实体。

```java
package cn.sticki.user.pojo;

import lombok.Data;

import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
public class UserFollow {

	/**
	 * id
	 */
	Integer id;

	/**
	 * 粉丝id
	 */
	Integer fansId;

	/**
	 * 关注者id
	 */
	Integer followId;

	/**
	 * 备注
	 */
	String note;

	/**
	 * 状态码 0->未关注;1->已关注
	 */
	Integer status;

	/**
	 * 创建时间
	 */
	Timestamp createTime;

	/**
	 * 是否已经删除，0未删除，1已删除
	 */
	Integer deleted;

}
```

**说明**：
- `fansId`：发起关注的用户（粉丝）。
- `followId`：被关注的用户。
- `status`：关注状态（0/1），避免快速点击产生重复数据，关注/取关通过状态翻转实现。

### 4.6.7 FollowView.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/FollowView.java`

**作用**：关注列表视图，关联了被关注用户的公开信息。

```java
package cn.sticki.user.pojo;

import lombok.Data;

import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
public class FollowView {

	/**
	 * id
	 */
	Integer id;

	/**
	 * 用户id
	 */
	Integer userId;

	/**
	 * 关注者id
	 */
	Integer followId;

	/**
	 * 备注
	 */
	String note;

	/**
	 * 关注状态码
	 */
	Integer status;

	/**
	 * 创建时间
	 */
	Timestamp createTime;

	/**
	 * 关注者用户名
	 */
	String username;

	/**
	 * 关注者昵称
	 */
	String nickname;

	/**
	 * 关注者院校代码
	 */
	Integer schoolCode;

	/**
	 * 关注者头像链接
	 */
	String avatarUrl;

	/**
	 * 关注者注册时间
	 */
	Timestamp registerTime;

}
```

**说明**：对应数据库视图 `follow_view`，把 `user_follow` 关联 `user` 表查询出被关注者基本信息，省去应用层二次查询。

### 4.6.8 FansView.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/FansView.java`

**作用**：粉丝列表视图，关联了粉丝的公开信息。

```java
package cn.sticki.user.pojo;

import lombok.Data;

import java.sql.Timestamp;

/**
 * @author 阿杆
 */
@Data
public class FansView {

	/**
	 * id
	 */
	Integer id;

	/**
	 * 用户id
	 */
	Integer userId;

	/**
	 * 粉丝id
	 */
	Integer fansId;

	/**
	 * 备注
	 */
	String note;

	/**
	 * 状态码
	 */
	Integer status;

	/**
	 * 创建时间
	 */
	Timestamp createTime;

	/**
	 * 粉丝用户名
	 */
	String username;

	/**
	 * 粉丝昵称
	 */
	String nickname;

	/**
	 * 粉丝院校代码
	 */
	Integer schoolCode;

	/**
	 * 粉丝头像链接
	 */
	String avatarUrl;

	/**
	 * 粉丝注册时间
	 */
	Timestamp registerTime;

}
```

**说明**：与 `FollowView` 对称，但展示的是"谁关注了我"的视角。

### 4.6.9 FollowViewListVO.java / FansViewListVO.java

**文件路径**：
- `user-server/src/main/java/cn/sticki/user/pojo/FollowViewListVO.java`
- `user-server/src/main/java/cn/sticki/user/pojo/FansViewListVO.java`

**作用**：分页列表 VO，继承通用 `ListVO<T>`。

```java
// FollowViewListVO.java
package cn.sticki.user.pojo;

import cn.sticki.common.result.ListVO;

/**
 * @author 阿杆
 */

public class FollowViewListVO extends ListVO<FollowView> {

	@Override
	public String toString() {
		return super.toString();
	}

}
```

```java
// FansViewListVO.java
package cn.sticki.user.pojo;

import cn.sticki.common.result.ListVO;

/**
 * @author 阿杆
 */
public class FansViewListVO extends ListVO<FansView> {

	@Override
	public String toString() {
		return super.toString();
	}

}
```

**说明**：`ListVO` 是项目通用的分页返回结构（含 records、total、pages 等），这里特化为关注/粉丝列表。

### 4.6.10 UserGeneral.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserGeneral.java`

**作用**：用户创作统计表实体。

```java
package cn.sticki.user.pojo;

import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

/**
 * @author durancer
 */
@Data
public class UserGeneral {

	/**
	 * id
	 */
	@TableId
	Integer id;

	/**
	 * 用户id
	 */
	Integer userId;

	/**
	 * 累计点赞数
	 */
	Integer likeNum;

	/**
	 * 粉丝数
	 */
	Integer fansNum;

	/**
	 * 评论数
	 */
	Integer commentNum;

	/**
	 * 收藏数
	 */
	Integer collectNum;

	/**
	 * 访问数
	 */
	Integer viewNum;

	/**
	 * 博客数
	 */
	Integer blogNum;

	/**
	 * 作者周排行
	 */
	Integer weekRank;

	/**
	 * 作者总排行
	 */
	Integer totalRank;

	/**
	 * 是否已经删除，0未删除，1已删除
	 */
	Integer deleted;

}
```

**说明**：所有创作相关计数都集中在一张表，便于排行榜统计；定时任务每日核对。

### 4.6.11 UserLoginBO.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserLoginBO.java`

**作用**：登录成功返回的业务对象，在 `User` 基础上增加院校名称。

```java
package cn.sticki.user.pojo;

import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * @author 阿杆
 */
@EqualsAndHashCode(callSuper = true)
@Data
public class UserLoginBO extends User {

	/**
	 * 院校名称
	 */
	String schoolName;

}
```

**说明**：继承 `User`，添加 `schoolName` 字段，登录返回时一并给出院校中文名，避免前端再发请求查询。

### 4.6.12 UserRegisterBO.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/pojo/UserRegisterBO.java`

**作用**：用户注册请求 BO，携带校验注解。

```java
package cn.sticki.user.pojo;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import org.hibernate.validator.constraints.Length;
import org.hibernate.validator.constraints.Range;

/**
 * 用户注册业务类
 *
 * @author 阿杆
 */
@Data
public class UserRegisterBO {

	/**
	 * 用户名
	 */
	@NotNull
	@Pattern(regexp = "^[a-zA-Z0-9_-]{5,16}$", message = "用户名不合符要求")
	String username;

	/**
	 * 密码
	 */
	@NotNull
	@Pattern(regexp = "^[a-zA-Z0-9!@#$%^&*?_-]{5,20}$", message = "密码不合符要求")
	String password;

	/**
	 * 邮箱
	 */
	@NotNull
	@Email
	String mail;

	/**
	 * 手机号
	 */
	@NotNull
	@Length(min = 11, max = 11, message = "手机号错误")
	String mobile;

	/**
	 * 邮箱验证码
	 */
	@NotBlank(message = "邮箱验证码不能为空")
	String mailVerify;

	/**
	 * 院校代码
	 */
	@NotNull(message = "院校代码不能为空")
	@Range(min = 300, max = 99999, message = "院校代码异常")
	Integer schoolCode;

}
```

**说明**：
- 用户名：5-16 位字母数字下划线减号。
- 密码：5-20 位字母数字特殊字符。
- 邮箱：`@Email` 校验格式。
- 手机号：固定 11 位。
- 院校代码：范围 300~99999（教育部院校代码区间）。
- 校验注解由 Controller 上的 `@Validated` 触发。

## 4.7 服务层（Service）

### 4.7.1 LoginService.java / LoginServiceImpl.java

**文件路径**：
- `user-server/src/main/java/cn/sticki/user/service/LoginService.java`
- `user-server/src/main/java/cn/sticki/user/service/impl/LoginServiceImpl.java`

**作用**：用户登录服务。

```java
// LoginService.java
package cn.sticki.user.service;

import cn.sticki.user.pojo.UserLoginBO;

/**
 * @author 阿杆
 */
public interface LoginService {

	/**
	 * 用户登录服务
	 *
	 * @param username 用户名
	 * @param password 密码
	 * @return 匹配到的信息
	 */
	UserLoginBO login(String username, String password);

}
```

```java
// LoginServiceImpl.java
package cn.sticki.user.service.impl;

import cn.sticki.common.result.RestResult;
import cn.sticki.resource.client.ResourceClient;
import cn.sticki.user.mapper.UserSafetyMapper;
import cn.sticki.user.mapper.UserViewMapper;
import cn.sticki.user.pojo.UserLoginBO;
import cn.sticki.user.pojo.UserSafety;
import cn.sticki.user.pojo.UserView;
import cn.sticki.user.service.LoginService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * @author 阿杆
 */
@Slf4j
@Service
public class LoginServiceImpl implements LoginService {

	@Resource
	private UserSafetyMapper userSafetyMapper;

	@Resource
	private PasswordEncoder encoder;

	@Resource
	private UserViewMapper userViewMapper;

	@Resource
	private ResourceClient resourceClient;

	@Override
	public UserLoginBO login(String username, String password) {
		LambdaQueryWrapper<UserSafety> wrapper = new LambdaQueryWrapper<>();
		wrapper.eq(UserSafety::getUsername, username);
		UserSafety user = userSafetyMapper.selectOne(wrapper);
		if (Objects.nonNull(user) && encoder.matches(password, user.getPassword())) {
			// 查询用户信息
			UserView userView = userViewMapper.selectById(user.getUserId());
			// 查询院校名称
			UserLoginBO userLoginBO = new UserLoginBO();
			BeanUtils.copyProperties(userView, userLoginBO);
			RestResult<String> universityName = resourceClient.getUniversityName(userView.getSchoolCode());
			userLoginBO.setSchoolName(universityName.getData());
			return userLoginBO;
		}
		return null;
	}

}
```

**说明**：
1. 通过用户名查询 `user_safety` 表获取密码哈希。
2. 使用 `PasswordEncoder.matches` 校验明文密码与哈希是否匹配（防时序攻击）。
3. 校验通过后查询 `user_view` 获取用户基本信息。
4. 通过 `ResourceClient` 远程查询院校中文名称。
5. 把用户信息复制到 `UserLoginBO` 返回；失败返回 null（由 Controller 抛业务异常）。

### 4.7.2 RegisterService.java / RegisterServiceImpl.java

**文件路径**：
- `user-server/src/main/java/cn/sticki/user/service/RegisterService.java`
- `user-server/src/main/java/cn/sticki/user/service/impl/RegisterServiceImpl.java`

**作用**：用户注册服务，包含发送邮箱验证码和注册逻辑。

```java
// RegisterService.java
package cn.sticki.user.service;

import cn.sticki.common.result.RestResult;
import cn.sticki.user.pojo.UserRegisterBO;
import cn.sticki.user.pojo.UserSafety;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * @author 阿杆
 */
public interface RegisterService extends IService<UserSafety> {

	/**
	 * 用户注册
	 *
	 * @param userRegisterBO 用户注册信息
	 * @return 返回一个bool值，表示成功或失败
	 */
	RestResult<Object> register(UserRegisterBO userRegisterBO);

	/**
	 * 发送邮件验证码，若该邮箱已经被其他账号绑定，则返回null
	 *
	 * @param mailAddress 邮箱地址
	 * @return 返回发送结果
	 */
	RestResult<Object> sendMailVerify(String mailAddress);

}
```

```java
// RegisterServiceImpl.java
package cn.sticki.user.service.impl;

import cn.sticki.common.exception.MapperException;
import cn.sticki.common.regex.RegexUtils;
import cn.sticki.common.result.RestResult;
import cn.sticki.common.tool.utils.RandomUtils;
import cn.sticki.resource.client.MessageClient;
import cn.sticki.resource.client.pojo.MailDTO;
import cn.sticki.user.config.UserConfig;
import cn.sticki.user.mapper.UserGeneralMapper;
import cn.sticki.user.mapper.UserMapper;
import cn.sticki.user.mapper.UserSafetyMapper;
import cn.sticki.user.pojo.User;
import cn.sticki.user.pojo.UserGeneral;
import cn.sticki.user.pojo.UserRegisterBO;
import cn.sticki.user.pojo.UserSafety;
import cn.sticki.user.service.RegisterService;
import cn.sticki.user.service.UserService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.concurrent.TimeUnit;

import static cn.sticki.user.utils.RedisConstants.REGISTER_MAIL_CODE_KEY;
import static cn.sticki.user.utils.RedisConstants.REGISTER_MAIL_CODE_TTL;

/**
 * @author 阿杆
 */
@Slf4j
@Service
@Transactional(rollbackFor = Exception.class)
public class RegisterServiceImpl extends ServiceImpl<UserSafetyMapper, UserSafety> implements RegisterService {

	@Resource
	private UserSafetyMapper userSafetyMapper;

	@Resource
	private MessageClient messageClient;

	@Resource
	private UserService userService;

	@Resource
	private UserMapper userMapper;

	@Resource
	private StringRedisTemplate stringRedisTemplate;

	@Resource
	private PasswordEncoder passwordEncoder;

	@Resource
	private UserGeneralMapper userGeneralMapper;

	@Override
	public RestResult<Object> sendMailVerify(String mailAddress) {
		// 1.校验邮箱
		if (!RegexUtils.isEmailInvalid(mailAddress)) {
			// 1.2.如果不符合，返回错误信息
			return RestResult.fail("不存在的邮箱");
		}
		// 2.检查上一次发送时间，此处并未记录真实发送时间，仅通过验证码的ttl来判断
		String key = REGISTER_MAIL_CODE_KEY + mailAddress;
		int sendCodeInterval = 60;
		Long keyExpire = stringRedisTemplate.getExpire(key);
		log.debug("check REGISTER_MAIL_CODE_TTL,{}", keyExpire);
		if (keyExpire != null && REGISTER_MAIL_CODE_TTL - keyExpire < sendCodeInterval) {
			// 2.1不合符，拒绝发送
			return RestResult.fail("发送频繁");
		}
		// 3.检查邮箱是否已经被注册
		if (userSafetyMapper.selectByMail(mailAddress) != null) {
			return RestResult.fail("该邮箱已被注册");
		}
		// 4.满足条件，生成验证码
		String code = RandomUtils.randomNumber(6).toString();
		// 4.1.存入redis
		stringRedisTemplate.opsForValue().set(key, code, REGISTER_MAIL_CODE_TTL, TimeUnit.SECONDS);
		// 5.发送邮件
		MailDTO mailDTO = new MailDTO();
		mailDTO.setFrom("校园博客");
		mailDTO.setTo(mailAddress);
		mailDTO.setSubject("校园博客注册验证码");
		mailDTO.setText("亲爱的用户：\n" + "你正在注册校园博客，你的邮箱验证码为：" + code + "，此验证码有效时长5分钟，请勿转发他人。");
		// 发送邮件return
		messageClient.sendMail(mailDTO);
		return RestResult.ok();
	}

	@Override
	public RestResult<Object> register(UserRegisterBO userRegisterBO) {
		// 1. 检查验证码是否正确
		if (!checkMailVerify(userRegisterBO.getMail(), userRegisterBO.getMailVerify())) {
			return RestResult.fail("验证码错误");
		}
		// 2.检查用户名是否已经存在
		if (userService.getByUsername(userRegisterBO.getUsername()) != null) {
			return RestResult.fail("用户名已存在");
		}
		// 3.检查手机号是否存在，因为暂时没有核实手机号码的验证码，所以就先将就一下
		String mobile = userRegisterBO.getMobile();
		if (mobile == null || lambdaQuery().eq(UserSafety::getMobile, mobile).exists()) {
			return RestResult.fail("该手机号已被注册");
		}
		// 4.检查完毕，插入数据
		User user = new User();
		user.setSchoolCode(userRegisterBO.getSchoolCode());
		user.setUsername(userRegisterBO.getUsername());
		user.setNickname(userRegisterBO.getUsername());
		user.setAvatarUrl(UserConfig.DefaultAvatar);
		user.setRegisterTime(new Timestamp(System.currentTimeMillis()));
		if (userMapper.insert(user) != 1) {
			throw new MapperException("注册失败，信息异常", user);
		}
		log.info("新用户注册：id->{}", user.getId());
		UserSafety userSafety = new UserSafety();
		BeanUtils.copyProperties(userRegisterBO, userSafety);
		userSafety.setUserId(user.getId());
		// 5. 密码加密后再存入数据库
		userSafety.setPassword(passwordEncoder.encode(userRegisterBO.getPassword()));
		if (userSafetyMapper.insert(userSafety) != 1) {
			throw new MapperException("注册失败，信息异常", userSafety);
		}
		// 6.从redis中删除验证码
		stringRedisTemplate.delete(REGISTER_MAIL_CODE_KEY + userRegisterBO.getMail());
		// 7. 增加用户数据统计表数据
		UserGeneral userGeneral = new UserGeneral();
		userGeneral.setUserId(user.getId());
		if (userGeneralMapper.insert(userGeneral) != 1) {
			throw new MapperException("注册失败，信息异常", userGeneral);
		}
		return RestResult.ok();
	}

	/**
	 * 验证码检查
	 *
	 * @param mailAddress 邮件地址
	 * @param code        待核对的验证码
	 * @return 验证结果，成功或失败
	 */
	private boolean checkMailVerify(@Valid @NotNull String mailAddress, @NotNull String code) {
		// 此处读取缓存中的数据
		String key = REGISTER_MAIL_CODE_KEY + mailAddress;
		String verify = stringRedisTemplate.opsForValue().get(key);
		return code.equals(verify);
	}

}
```

**说明**：
- `@Transactional(rollbackFor = Exception.class)`：所有异常都触发回滚。
- `sendMailVerify` 流程：校验邮箱格式 → 通过 TTL 判断 60s 内是否已发送 → 检查邮箱是否已注册 → 生成 6 位验证码 → 存 Redis（5 分钟 TTL） → 调用 `MessageClient` 发送邮件。
- `register` 流程：校验验证码 → 检查用户名/手机号唯一 → 插入 `user` 表 → 密码加密后插入 `user_safety` 表 → 删除 Redis 验证码 → 初始化 `user_general` 统计记录。
- 任何一步插入失败都抛 `MapperException` 触发事务回滚。
- 默认头像取自 `UserConfig.DefaultAvatar`。

### 4.7.3 UserFollowService.java / UserFollowServiceImpl.java

**文件路径**：
- `user-server/src/main/java/cn/sticki/user/service/UserFollowService.java`
- `user-server/src/main/java/cn/sticki/user/service/impl/UserFollowServiceImpl.java`

**作用**：用户关注/粉丝关系服务。

```java
// UserFollowService.java
package cn.sticki.user.service;

import cn.sticki.user.pojo.FansViewListVO;
import cn.sticki.user.pojo.FollowViewListVO;
import cn.sticki.user.pojo.UserFollow;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * @author 阿杆
 */
public interface UserFollowService extends IService<UserFollow> {

	/**
	 * 关注用户，已关注的状态下则取消关注
	 *
	 * @param userId   用户id（操作者）
	 * @param followId 关注者的id
	 * @return 返回调用后是否为关注状态，若为关注则返回true、未关注则返回false
	 */
	boolean follow(int userId, int followId);

	/**
	 * 获取关注列表
	 *
	 * @param userId   用户od
	 * @param page     第几页
	 * @param pageSize 页大小
	 * @return 关注列表
	 */
	FollowViewListVO getFollowList(int userId, int page, int pageSize);

	/**
	 * 获取粉丝列表
	 *
	 * @param userId   用户od
	 * @param page     第几页
	 * @param pageSize 页大小
	 * @return 粉丝列表
	 */
	FansViewListVO getFansList(int userId, int page, int pageSize);

	/**
	 * 获取关注列表id
	 *
	 * @param userId 用户id
	 * @return id列表
	 */
	List<Integer> getFollowIdList(int userId);

}
```

```java
// UserFollowServiceImpl.java
package cn.sticki.user.service.impl;

import cn.sticki.common.exception.BusinessException;
import cn.sticki.user.mapper.FansViewMapper;
import cn.sticki.user.mapper.FollowViewMapper;
import cn.sticki.user.mapper.UserFollowMapper;
import cn.sticki.user.pojo.*;
import cn.sticki.user.service.UserFollowService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;

/**
 * @author 阿杆
 */
@Slf4j
@Service
public class UserFollowServiceImpl extends ServiceImpl<UserFollowMapper, UserFollow> implements UserFollowService {

	@Resource
	private FollowViewMapper followViewMapper;

	@Resource
	private FansViewMapper fansViewMapper;

	@Override
	public boolean follow(int userId, int followId) {
		if (userId == followId) {
			throw new BusinessException("不能关注自己");
		}
		// 关注用户，查询是否存在关注记录，若不存在，则添加记录，若存在，则取消记录
		UserFollow follow = lambdaQuery().eq(UserFollow::getFansId, userId).eq(UserFollow::getFollowId, followId).one();
		// 用户关注使用状态区分，用户快速点击的时候会存在insert多条数据的情况。
		if (Objects.nonNull(follow)) {
			// 用户的关注使用状态区分，把关注状态取反
			boolean isFollowed = follow.getStatus() == 1;
			lambdaUpdate().set(UserFollow::getStatus, isFollowed ? 0 : 1)
					.eq(UserFollow::getId, follow.getId()).update();
			return !isFollowed;
		} else {
			UserFollow userFollow = new UserFollow();
			userFollow.setFansId(userId);
			userFollow.setFollowId(followId);
			userFollow.setStatus(1);
			userFollow.setCreateTime(new Timestamp(System.currentTimeMillis()));
			// 不存在，添加记录，返回true
			this.save(userFollow);
			return true;
		}
	}

	@Override
	public FollowViewListVO getFollowList(int userId, int page, int pageSize) {
		// 获取关注列表
		LambdaQueryWrapper<FollowView> wrapper = new LambdaQueryWrapper<>();
		wrapper.eq(FollowView::getUserId, userId).eq(FollowView::getStatus, 1);
		IPage<FollowView> iPage = new Page<>(page, pageSize);
		followViewMapper.selectPage(iPage, wrapper);
		// 赋值返回
		FollowViewListVO listVO = new FollowViewListVO();
		BeanUtils.copyProperties(iPage, listVO);
		return listVO;
	}

	@Override
	public FansViewListVO getFansList(int userId, int page, int pageSize) {
		// 获取粉丝列表
		LambdaQueryWrapper<FansView> wrapper = new LambdaQueryWrapper<>();
		wrapper.eq(FansView::getUserId, userId).eq(FansView::getStatus, 1);
		IPage<FansView> iPage = new Page<>(page, pageSize);
		fansViewMapper.selectPage(iPage, wrapper);
		FansViewListVO listVO = new FansViewListVO();
		BeanUtils.copyProperties(iPage, listVO);
		return listVO;
	}

	@Override
	public List<Integer> getFollowIdList(int userId) {
		return followViewMapper.selectFollowIdByUserId(userId);
	}

}
```

**说明**：
- `follow`：禁止关注自己；通过查询是否已存在记录实现 toggle 语义：有记录则翻转 status，无记录则新增。
- 这种"状态翻转"设计避免了快速点击产生重复插入的问题。
- `getFollowList` / `getFansList`：基于 `follow_view` / `fans_view` 视图分页查询，只返回 `status=1` 的有效关注关系。
- `getFollowIdList`：仅返回关注者 id 列表，供其他服务判断"是否已关注"使用。

### 4.7.4 UserService.java / UserServiceImpl.java

**文件路径**：
- `user-server/src/main/java/cn/sticki/user/service/UserService.java`
- `user-server/src/main/java/cn/sticki/user/service/impl/UserServiceImpl.java`

**作用**：用户核心服务，封装用户信息查询、资料修改、密码修改、邮箱验证等。

```java
// UserService.java
package cn.sticki.user.service;

import cn.sticki.user.pojo.User;
import cn.sticki.user.pojo.UserGeneral;
import cn.sticki.user.pojo.UserView;
import com.baomidou.mybatisplus.extension.service.IService;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author 阿杆
 */
public interface UserService extends IService<UserView> {

	/**
	 * 获取用户信息
	 *
	 * @param id 用户id
	 * @return 用户信息
	 */
	User getById(Integer id);

	/**
	 * 获取用户信息
	 *
	 * @param username 用户名
	 * @return 用户信息
	 */
	User getByUsername(String username);

	/**
	 * 批量获取用户信息，并封装成key为userId,value为user的map
	 *
	 * @param userIdList 用户id列表
	 * @return 用户信息map，key为用户id，value为用户信息
	 */
	Map<Integer, UserView> getUserListMap(Set<Integer> userIdList);

	/**
	 * 获取用户创作信息
	 *
	 * @param userId 用户id
	 * @return 批量用户统计数据
	 */
	UserGeneral getUserGeneral(Integer userId);

	/**
	 * 批量查询用户各项数据统计
	 *
	 * @param userIdList 用户id列表
	 * @return 批量用户统计数据
	 */
	Map<Integer, UserGeneral> getUserGeneralListMap(List<Integer> userIdList);

	/**
	 * 移除用户
	 *
	 * @param id 用户id
	 * @return 是否删除成功
	 */
	boolean removeById(Integer id);

	/**
	 * 检查密码是否正确
	 *
	 * @param id       用户id
	 * @param password 密码
	 * @return 是否验证成功
	 */
	boolean checkPassword(Integer id, String password);

	/**
	 * 修改密码
	 *
	 * @param id       用户id
	 * @param password 新密码
	 * @return 是否修改成功
	 */
	boolean updatePasswordById(Integer id, String password);

	/**
	 * 更新用户头像
	 *
	 * @param id         用户id
	 * @param avatarFile 头像文件
	 * @return 资源链接
	 */
	String updateAvatar(Integer id, MultipartFile avatarFile);

	/**
	 * 更新用户昵称
	 *
	 * @param id       用户id
	 * @param nickname 用户昵称
	 * @return 是否更新成功
	 */
	boolean updateNickname(Integer id, String nickname);

	/**
	 * 更新用户的院校代码
	 *
	 * @param id         用户id
	 * @param schoolCode 院校代码
	 * @return 是否更新成功
	 */
	boolean updateSchoolCode(Integer id, Integer schoolCode);

	/**
	 * 更新用户邮箱
	 *
	 * @param id   用户id
	 * @param mail 新邮箱
	 * @return 是否更新成功
	 */
	boolean updateMail(Integer id, String mail);

	/**
	 * 发送邮箱验证码
	 *
	 * @param id 用户id
	 * @return 是否发送成功
	 */
	boolean sendMailVerify(Integer id);

	/**
	 * 检查验证码
	 *
	 * @param id     用户id
	 * @param verify 验证码
	 * @return 是否验证成功
	 */
	boolean checkMailVerify(Integer id, String verify);

}
```

```java
// UserServiceImpl.java
package cn.sticki.user.service.impl;

import cn.sticki.common.exception.BusinessException;
import cn.sticki.common.exception.MapperException;
import cn.sticki.common.result.RestResult;
import cn.sticki.common.tool.utils.RandomUtils;
import cn.sticki.resource.client.MessageClient;
import cn.sticki.resource.client.ResourceClient;
import cn.sticki.resource.client.pojo.MailDTO;
import cn.sticki.user.config.UserConfig;
import cn.sticki.user.mapper.UserGeneralMapper;
import cn.sticki.user.mapper.UserMapper;
import cn.sticki.user.mapper.UserSafetyMapper;
import cn.sticki.user.mapper.UserViewMapper;
import cn.sticki.user.pojo.User;
import cn.sticki.user.pojo.UserGeneral;
import cn.sticki.user.pojo.UserSafety;
import cn.sticki.user.pojo.UserView;
import cn.sticki.user.service.UserService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static cn.sticki.user.utils.RedisConstants.*;

/**
 * @author 阿杆
 */
@Slf4j
@Service
@Transactional(rollbackFor = Exception.class)
public class UserServiceImpl extends ServiceImpl<UserViewMapper, UserView> implements UserService {

	@Resource
	private UserMapper userMapper;

	@Resource
	private UserGeneralMapper userGeneralMapper;

	@Resource
	private UserSafetyMapper userSafetyMapper;

	@Resource
	private PasswordEncoder passwordEncoder;

	@Resource
	private MessageClient messageClient;

	@Resource
	private ResourceClient resourceClient;

	@Resource
	private RedisTemplate<String, String> redisTemplate;

	@Resource
	private RedisTemplate<String, Object> objectRedisTemplate;

	@Override
	public User getById(Integer id) {
		// 1. 构造redis key
		String key = USER_SERVICE_INFO_KEY + id;
		// 2. 尝试从redis获取
		User user = (User) objectRedisTemplate.opsForValue().get(key);
		if (user != null) {
			// 3. 存在，直接返回
			return user;
		}
		// 4. 不存在，查数据库
		user = super.getById(id);
		if (user != null) {
			// 4.1 查询成功，存入redis
			objectRedisTemplate.opsForValue().set(key, user, USER_SERVICE_INFO_TTL, TimeUnit.SECONDS);
		}
		// 5. 返回信息
		return user;
	}

	@Override
	public UserView getByUsername(String username) {
		return lambdaQuery().eq(UserView::getUsername, username).one();
	}

	@Override
	public Map<Integer, UserView> getUserListMap(Set<Integer> userIdList) {
		if (userIdList == null || userIdList.size() == 0) {
			return null;
		}
		List<UserView> userViewList = query().getBaseMapper().selectBatchIds(userIdList);
		HashMap<Integer, UserView> userMap = new HashMap<>(userIdList.size());
		for (UserView user : userViewList) {
			userMap.put(user.getId(), user);
		}
		return userMap;
	}

	@Override
	public UserGeneral getUserGeneral(Integer userId) {
		if (userId == null) {
			return null;
		}
		LambdaQueryWrapper<UserGeneral> wrapper = new LambdaQueryWrapper<>();
		wrapper.eq(UserGeneral::getUserId, userId);
		return userGeneralMapper.selectOne(wrapper);
	}

	@Override
	public Map<Integer, UserGeneral> getUserGeneralListMap(List<Integer> userIdList) {
		if (userIdList == null || userIdList.size() == 0) {
			return null;
		}
		LambdaQueryWrapper<UserGeneral> wrapper = new LambdaQueryWrapper<>();
		wrapper.in(UserGeneral::getUserId, userIdList);
		List<UserGeneral> userGenerals = userGeneralMapper.selectList(wrapper);
		HashMap<Integer, UserGeneral> userGeneralMap = new HashMap<>(userIdList.size());
		for (UserGeneral userGeneral : userGenerals) {
			userGeneralMap.put(userGeneral.getUserId(), userGeneral);
		}
		return userGeneralMap;
	}

	@Override
	public boolean removeById(Integer id) {
		// 由于user表当中username字段为唯一索引，且该项目使用了逻辑删除
		// 所以我重写了userMapper的deleteById方法，将deleted字段值修改为id
		// user_safety也是一样
		if (userSafetyMapper.deleteById(id) == 1 && userMapper.deleteById(id) == 1) {
			return true;
		}
		throw new MapperException("删除失败", "remove by id error,id->" + id);
	}

	@Override
	public boolean checkPassword(Integer id, String password) {
		UserSafety userSafety = userSafetyMapper.selectById(id);
		return passwordEncoder.matches(password, userSafety.getPassword());
	}

	@Override
	public boolean updatePasswordById(Integer id, String password) {
		String encode = passwordEncoder.encode(password);
		return userSafetyMapper.updatePasswordById(id, encode) > 0;
	}

	@Override
	public String updateAvatar(Integer id, MultipartFile avatarFile) {
		log.debug("updateAvatar,id->{}, fileName->{}", id, avatarFile.getOriginalFilename());
		// 默认头像才需要更新数据库，非默认头像无需更新数据库
		User user = userMapper.selectById(id);
		if (UserConfig.DefaultAvatar.equals(user.getAvatarUrl())) {
			// 拼接文件名的字符串，使用 userid+username 的格式来命名文件
			user.setAvatarUrl(user.getId() + "_" + user.getUsername());
			objectRedisTemplate.delete(USER_SERVICE_INFO_KEY + id);
			userMapper.updateById(user);
		}
		RestResult<String> result = resourceClient.uploadAvatarImage(avatarFile, user.getAvatarUrl());
		return result.getStatus() ? result.getData() : null;
	}

	@Override
	public boolean updateNickname(Integer id, String nickname) {
		User user = new User();
		user.setId(id);
		user.setNickname(nickname);
		objectRedisTemplate.delete(USER_SERVICE_INFO_KEY + id);
		return userMapper.updateById(user) == 1;
	}

	@Override
	public boolean updateSchoolCode(Integer id, Integer schoolCode) {
		User user = new User();
		user.setId(id);
		user.setSchoolCode(schoolCode);
		objectRedisTemplate.delete(USER_SERVICE_INFO_KEY + id);
		return userMapper.updateById(user) == 1;
	}

	@Override
	public boolean updateMail(Integer id, String mail) {
		objectRedisTemplate.delete(USER_SERVICE_INFO_KEY + id);
		return userSafetyMapper.updateMailById(id, mail) > 0;
	}

	@Override
	public boolean sendMailVerify(Integer id) {
		// 0. 构造redis key
		String key = USER_SERVICE_MAIL_CODE_KEY + id;
		// 1. 查询当前用户的最近发送记录，通过ttl判断
		Long expire = redisTemplate.getExpire(key);
		// 允许的发送时间间隔
		int sendCodeInterval = 60;
		if (expire != null && USER_SERVICE_MAIL_CODE_TTL - expire < sendCodeInterval) {
			// 1.1 若时间不为空且未超过固定的时间间隔，则不允许发送
			throw new BusinessException("发送频繁");
		}
		// 2 若为空或已经超过固定的时间间隔，则允许发送
		// 2.1 查询用户的邮箱
		UserSafety userSafety = userSafetyMapper.selectById(id);
		// 2.2 生成验证码，并构造发送邮件类型
		String code = RandomUtils.generator(6);
		MailDTO mailDTO = new MailDTO();
		mailDTO.setFrom("校园博客");
		mailDTO.setTo(userSafety.getMail());
		mailDTO.setSubject("校园博客验证码");
		mailDTO.setText("亲爱的用户：\n" + "你正在操作你的账户信息，你的邮箱验证码为：" + code + "，此验证码有效时长5分钟，请勿转发他人。");
		// 3. 将验证码保存到redis
		redisTemplate.opsForValue().set(key, code, USER_SERVICE_MAIL_CODE_TTL, TimeUnit.SECONDS);
		// 4. 发送邮件
		RestResult<Object> result = messageClient.sendMail(mailDTO);
		return result.getStatus();
	}

	@Override
	public boolean checkMailVerify(Integer id, @Valid @NotNull String verify) {
		String code = redisTemplate.opsForValue().get(USER_SERVICE_MAIL_CODE_KEY + id);
		return verify.equals(code);
	}

}
```

**说明**：
- `getById`：经典的"先查 Redis → 未命中查 DB → 回写 Redis"缓存模式，TTL 30 分钟。
- `getUserListMap` / `getUserGeneralListMap`：批量查询并转成 `Map<userId, 实体>`，方便上游根据 id 快速取值。
- `removeById`：逻辑删除。因为 `username` 是唯一索引，直接把 `deleted` 置 1 会导致同用户名无法重新注册，所以把 `deleted` 改为 `id`（一个不冲突的值）。
- `updateAvatar`：仅当用户使用默认头像时才更新数据库头像字段为 `id_username`（作为资源服务中的文件名）；非默认头像直接覆盖上传。
- `updateNickname` / `updateSchoolCode` / `updateMail`：更新前先删 Redis 缓存，保证一致性。
- `sendMailVerify`：通过 TTL 判断 60s 发送间隔；验证码存 Redis 5 分钟。
- `checkMailVerify`：直接对比 Redis 中的验证码，不消耗（删验证码可改为一次性使用，当前实现允许重复使用直到 TTL 过期）。

## 4.8 数据访问层（Mapper）

### 4.8.1 UserMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/UserMapper.java`

**作用**：用户主表 Mapper，重写 `deleteById` 实现自定义逻辑删除。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.User;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

import java.io.Serializable;

/**
 * @author 阿杆
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {

	/**
	 * 根据 ID 删除
	 *
	 * @param id 主键ID
	 * @return 影响数据行
	 */
	@Override
	int deleteById(Serializable id);

}
```

**说明**：重写 `deleteById`，配合 XML 中的自定义 SQL，把 `deleted` 字段改为 `id` 而非 1，避免 username 唯一索引冲突。

### 4.8.2 UserSafetyMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/UserSafetyMapper.java`

**作用**：用户安全信息 Mapper，提供按邮箱查询、更新密码/邮箱、自定义逻辑删除。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.UserSafety;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.io.Serializable;

/**
 * @author 阿杆
 */
@Mapper
public interface UserSafetyMapper extends BaseMapper<UserSafety> {

	/**
	 * 通过邮箱查找用户账号密码信息
	 *
	 * @param mail 邮箱
	 * @return 用户账号安全数据
	 */
	@Select("select * from `user`.`user_safety` where `mail` = #{mail}")
	UserSafety selectByMail(String mail);

	/**
	 * 更新密码
	 *
	 * @param id       用户id
	 * @param password 密码
	 * @return 影响的行数
	 */
	@Update("update `user`.`user_safety` set `password` = #{password} where `user_id` = #{id};")
	int updatePasswordById(Integer id, String password);

	/**
	 * 更新邮箱
	 *
	 * @param id   用户id
	 * @param mail 新邮箱
	 * @return 影响的行数
	 */
	@Update("update `user`.`user_safety` set `mail` = #{mail} where `user_id` = #{id} ")
	int updateMailById(Integer id, String mail);

	/**
	 * 根据 ID 删除
	 *
	 * @param id 主键ID
	 * @return 影响的行数
	 */
	@Override
	@Update("update `user_safety` set `deleted` = #{id} where `user_id` = #{id} and `deleted` = 0")
	int deleteById(Serializable id);

}
```

**说明**：
- `selectByMail`：注册时检查邮箱是否已存在。
- `updatePasswordById` / `updateMailById`：精确更新单个字段。
- `deleteById`：与 `UserMapper.deleteById` 同样的逻辑删除策略。

### 4.8.3 UserViewMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/UserViewMapper.java`

**作用**：用户视图 Mapper（无自定义方法）。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.UserView;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * @author 阿杆
 */
@Mapper
public interface UserViewMapper extends BaseMapper<UserView> {

}
```

**说明**：直接继承 `BaseMapper<UserView>`，所有 CRUD 来自 MyBatis-Plus 默认实现。`UserView` 对应视图 `user_view`，自动过滤已删除用户。

### 4.8.4 UserBasicMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/UserBasicMapper.java`

**作用**：用户基本信息 Mapper（无自定义方法）。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.UserBasic;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * @author 阿杆
 */
@Mapper
public interface UserBasicMapper extends BaseMapper<UserBasic> {

}
```

**说明**：备用 Mapper，当前业务中暂未直接使用，预留给未来"用户扩展资料"功能。

### 4.8.5 UserFollowMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/UserFollowMapper.java`

**作用**：关注关系表 Mapper（无自定义方法）。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.UserFollow;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * @author 阿杆
 */
@Mapper
public interface UserFollowMapper extends BaseMapper<UserFollow> {

}
```

**说明**：关注/取关通过 MyBatis-Plus 的 `lambdaQuery` / `lambdaUpdate` 链式 API 实现，无需自定义 SQL。

### 4.8.6 FollowViewMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/FollowViewMapper.java`

**作用**：关注视图 Mapper，提供按用户 id 查询关注者 id 列表的方法。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.FollowView;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * @author 阿杆
 */
@Mapper
public interface FollowViewMapper extends BaseMapper<FollowView> {

	/**
	 * 获取用户关注作者的id列表
	 *
	 * @param userId 用户id
	 * @return 被用户关注的id列表
	 */
	@Select("select follow_id from user.follow_view where user_id = #{userId} and status = 1;")
	List<Integer> selectFollowIdByUserId(int userId);

}
```

**说明**：`selectFollowIdByUserId` 仅返回关注者 id 列表，用于 Feign 接口 `getFollowIdList`，性能比查全字段高。

### 4.8.7 FansViewMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/FansViewMapper.java`

**作用**：粉丝视图 Mapper（无自定义方法）。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.FansView;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * @author 阿杆
 */
@Mapper
public interface FansViewMapper extends BaseMapper<FansView> {

}
```

**说明**：粉丝列表分页通过 `selectPage` 实现，无需自定义 SQL。

### 4.8.8 UserGeneralMapper.java

**文件路径**：`user-server/src/main/java/cn/sticki/user/mapper/UserGeneralMapper.java`

**作用**：用户统计 Mapper，提供批量插入和各项统计字段的增量更新方法。

```java
package cn.sticki.user.mapper;

import cn.sticki.user.pojo.UserGeneral;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * @author durance
 */
@Mapper
public interface UserGeneralMapper extends BaseMapper<UserGeneral> {

	/**
	 * 批量添加用户统计信息
	 *
	 * @param userIds 用户id数组
	 * @return 影响行数
	 */
	Integer insertAllUser(@Param("userIds") Integer[] userIds);

	/**
	 * 增加访问数
	 *
	 * @param userId 用户id
	 * @return 影响行数
	 */
	Integer updateViewNumByUserId(@Param("userId") Integer userId);

	/**
	 * 修改点赞数
	 *
	 * @param userId 用户id
	 * @param num    修改的量
	 * @return 影响行数
	 */
	Integer updateLikeNumByUserId(@Param("userId") Integer userId, @Param("num") Integer num);

	/**
	 * 修改粉丝数
	 *
	 * @param userId 用户id
	 * @param num    修改的量
	 * @return 影响行数
	 */
	Integer updateFansNumByUserId(@Param("userId") Integer userId, @Param("num") Integer num);

	/**
	 * 修改评论数
	 *
	 * @param userId 用户id
	 * @param num    修改的量
	 * @return 影响行数
	 */
	Integer updateCommentNumByUserId(@Param("userId") Integer userId, @Param("num") Integer num);

	/**
	 * 修改收藏数
	 *
	 * @param userId 用户id
	 * @param num    修改的量
	 * @return 影响行数
	 */
	Integer updateCollectNumByUserId(@Param("userId") Integer userId, @Param("num") Integer num);

	/**
	 * 修改博客数
	 *
	 * @param userId 用户id
	 * @param num    修改的量
	 * @return 影响行数
	 */
	Integer updateBlogNumByUserId(@Param("userId") Integer userId, @Param("num") Integer num);

}
```

**说明**：
- `insertAllUser`：批量插入用户统计记录，配合 `<foreach>` 实现。
- `updateXxxNumByUserId`：所有统计字段都用相对增量更新（`field = field + #{num}`），支持 +1/-1，保证并发安全。
- `updateViewNumByUserId` 没有 `num` 参数，固定 +1，因为访问只会增加。

## 4.9 MyBatis XML 映射文件

### 4.9.1 UserMapper.xml

**文件路径**：`user-server/src/main/resources/mapper/UserMapper.xml`

**作用**：自定义 `deleteById` SQL，把 `deleted` 字段值改为用户 id，绕开 username 唯一索引。

```xml
<?xml version="1.0" encoding="UTF-8" ?>
<!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd" >
<mapper namespace="cn.sticki.user.mapper.UserMapper">
	<update id="deleteById">
		update `user`
		set `deleted` = ${id}
		where `id` = ${id}
		  and `deleted` = 0
	</update>
</mapper>
```

**说明**：
- 使用 `${id}` 而非 `#{id}`（直接拼接）。此处 `id` 来自 `Serializable`，已由 Java 强类型保证安全。
- 这种"用 id 作为删除标记"的方案让被删除用户的 username 可以被重新注册（唯一索引 `username` 不再冲突）。

### 4.9.2 UserGeneralMapper.xml

**文件路径**：`user-server/src/main/resources/mapper/UserGeneralMapper.xml`

**作用**：实现 `UserGeneralMapper` 中自定义方法的 SQL，主要是批量插入和增量更新。

```xml
<?xml version="1.0" encoding="UTF-8" ?>
<!DOCTYPE mapper
		PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
		"http://mybatis.org/dtd/mybatis-3-mapper.dtd">

<mapper namespace="cn.sticki.user.mapper.UserGeneralMapper">

	<insert id="insertAllUser" parameterType="integer">
		insert user_general(`user_id`) values
		<foreach collection="userIds" separator="),(" item="item" open="(" close=")">
			${item}
		</foreach>
	</insert>

	<update id="updateViewNumByUserId" parameterType="integer">
		update `user_general`
		set `view_num` = `view_num` + 1
		where `user_id` = #{userId}
		  and `deleted` = 0
	</update>

	<update id="updateLikeNumByUserId" parameterType="cn.sticki.user.pojo.UserGeneral">
		update `user_general`
		set `like_num` = `like_num` + #{num}
		where `user_id` = #{userId}
		  and `deleted` = 0
	</update>

	<update id="updateFansNumByUserId" parameterType="cn.sticki.user.pojo.UserGeneral">
		update `user_general`
		set `fans_num` = `fans_num` + #{num}
		where `user_id` = #{userId}
		  and `deleted` = 0
	</update>

	<update id="updateCommentNumByUserId" parameterType="cn.sticki.user.pojo.UserGeneral">
		update `user_general`
		set `comment_num` = `comment_num` + #{num}
		where `user_id` = #{userId}
		  and `deleted` = 0
	</update>

	<update id="updateCollectNumByUserId" parameterType="cn.sticki.user.pojo.UserGeneral">
		update `user_general`
		set `collect_num` = `collect_num` + #{num}
		where `user_id` = #{userId}
		  and `deleted` = 0
	</update>

	<update id="updateBlogNumByUserId" parameterType="cn.sticki.user.pojo.UserGeneral">
		update `user_general`
		set `blog_num` = `blog_num` + #{num}
		where `user_id` = #{userId}
		  and `deleted` = 0
	</update>

</mapper>
```

**说明**：
- `insertAllUser`：用 `<foreach>` 拼出 `values (id1),(id2),(id3)` 形式的批量 insert。
- 各 update 语句都加了 `and deleted = 0` 条件，避免误更新已逻辑删除的统计记录。
- 增量更新通过 `+ #{num}` 实现，`num` 可正可负，天然支持增减操作。

## 4.10 配置文件

### 4.10.1 application.yml

**文件路径**：`user-server/src/main/resources/application.yml`

**作用**：本地配置（端口、默认头像）。

```yaml
server:
  port: 40010

user:
  default-avatar: default_avatar.jpg # 注册时自动填充的头像文件名
```

**说明**：
- 服务端口 `40010`。
- `user.default-avatar` 被注入到 `UserConfig.DefaultAvatar`，注册新用户时填充默认头像文件名。

### 4.10.2 bootstrap.yml

**文件路径**：`user-server/src/main/resources/bootstrap.yml`

**作用**：Nacos 配置中心引导配置，加载共享配置。

```yaml
spring:
  application:
    name: @artifactId@
  cloud:
    nacos:
      server-addr: 192.168.10.100:8848 # nacos地址
      config:
        file-extension: yaml
        shared-configs:
          - data-id: public-mybatis-plus.yaml
            refresh: true
          - data-id: public-security.yaml
            refresh: true
          - data-id: default-redis.yaml
            refresh: true
          - data-id: default-springmvc.yaml
            refresh: true
          - data-id: default-feign.yaml
            refresh: true
          - data-id: default-rabbitmq.yaml
            refresh: true
```

**说明**：
- `@artifactId@`：Maven 资源过滤占位符，打包时替换为 pom 中的 `artifactId`（即 `user-server`）。
- Nacos 地址 `192.168.10.100:8848`，需在部署环境可达。
- `shared-configs`：引入 6 个共享配置，分别是 MyBatis-Plus、安全、Redis、SpringMVC、Feign、RabbitMQ。这些配置对所有微服务通用，避免每个服务重复写。
- `refresh: true`：开启配置热更新。

## 4.11 Dockerfile

**文件路径**：`user-server/Dockerfile`

**作用**：构建 user-server 的 Docker 镜像。

```dockerfile
# 设置JAVA版本
FROM amazoncorretto:17-alpine
# 指定存储卷, 任何向/tmp写入的信息都不会记录到容器存储层
VOLUME /tmp
# 拷贝运行JAR包
ARG JAR_FILE
ADD ${JAR_FILE} app.jar
# 设置JVM运行参数，限定内存大小，并设置时区为东八区
ENV JAVA_OPTS="\
-server \
-Xms256m \
-Xmx512m \
-XX:MetaspaceSize=256m \
-XX:MaxMetaspaceSize=512m \
-Duser.timezone=GMT+08 "
#空参数，方便创建容器时传参
ENV PARAMS=""
# 入口点， 执行JAVA运行命令
ENTRYPOINT ["sh","-c","java -jar $JAVA_OPTS /app.jar $PARAMS"]
```

**说明**：
- 基础镜像 `amazoncorretto:17-alpine`：Amazon 出品的 JDK 17 + Alpine 轻量系统，体积小。
- `VOLUME /tmp`：Spring Boot 默认临时目录挂载为卷，避免写容器层。
- JVM 参数：初始堆 256M、最大堆 512M、元空间 256~512M、时区 GMT+8。
- `PARAMS`：容器启动时可传入额外参数（如 `--server.port=xxx`），与 `JAVA_OPTS` 一起拼接到启动命令。

## 4.12 user-server/pom.xml

**文件路径**：`user-service/user-server/pom.xml`

**作用**：声明 user-server 所有依赖与构建插件。

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
	<parent>
		<artifactId>user-service</artifactId>
		<groupId>cn.sticki</groupId>
		<version>1.0.0</version>
	</parent>
	<modelVersion>4.0.0</modelVersion>

	<artifactId>user-server</artifactId>

	<dependencies>
		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>resource-client</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>resource-sdk</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>blog-client</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>comment-sdk</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>common-amqp</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>common-web</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>common-tool</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>common-regex</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>cn.sticki</groupId>
			<artifactId>common-redis</artifactId>
			<version>1.0.0</version>
		</dependency>

		<dependency>
			<groupId>com.alibaba.cloud</groupId>
			<artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
		</dependency>

		<dependency>
			<groupId>com.alibaba.cloud</groupId>
			<artifactId>spring-cloud-starter-alibaba-nacos-config</artifactId>
		</dependency>

		<dependency>
			<groupId>org.springframework.cloud</groupId>
			<artifactId>spring-cloud-starter-bootstrap</artifactId>
		</dependency>

		<dependency>
			<groupId>org.springframework.boot</groupId>
			<artifactId>spring-boot-starter-web</artifactId>
		</dependency>

		<dependency>
			<groupId>com.baomidou</groupId>
			<artifactId>mybatis-plus-spring-boot3-starter</artifactId>
		</dependency>

		<dependency>
			<groupId>com.alibaba</groupId>
			<artifactId>druid-spring-boot-3-starter</artifactId>
		</dependency>

		<dependency>
			<groupId>com.mysql</groupId>
			<artifactId>mysql-connector-j</artifactId>
			<scope>runtime</scope>
		</dependency>

		<dependency>
			<groupId>org.springframework.boot</groupId>
			<artifactId>spring-boot-starter-test</artifactId>
			<scope>test</scope>
		</dependency>

		<dependency>
			<groupId>org.jetbrains</groupId>
			<artifactId>annotations</artifactId>
			<scope>compile</scope>
		</dependency>

		<dependency>
			<groupId>cn.hutool</groupId>
			<artifactId>hutool-all</artifactId>
		</dependency>

		<dependency>
			<groupId>org.springframework.security</groupId>
			<artifactId>spring-security-crypto</artifactId>
		</dependency>

		<!-- redis依赖 -->
		<dependency>
			<groupId>org.springframework.boot</groupId>
			<artifactId>spring-boot-starter-data-redis</artifactId>
		</dependency>

		<dependency>
			<groupId>org.springframework.cloud</groupId>
			<artifactId>spring-cloud-loadbalancer</artifactId>
		</dependency>

		<dependency>
			<groupId>com.github.ben-manes.caffeine</groupId>
			<artifactId>caffeine</artifactId>
		</dependency>

		<!-- 参数校验依赖 -->
		<dependency>
			<groupId>org.hibernate.validator</groupId>
			<artifactId>hibernate-validator</artifactId>
		</dependency>

	</dependencies>

	<build>
		<plugins>
			<plugin>
				<groupId>org.springframework.boot</groupId>
				<artifactId>spring-boot-maven-plugin</artifactId>
				<executions>
					<execution>
						<goals>
							<!-- 可以把依赖的包都打包到生成的Jar包中 -->
							<goal>repackage</goal>
						</goals>
					</execution>
				</executions>
			</plugin>
			<plugin>
				<groupId>com.spotify</groupId>
				<artifactId>dockerfile-maven-plugin</artifactId>
				<version>1.3.6</version>
				<configuration>
					<repository>${docker.space}/${project.artifactId}</repository>
					<buildArgs>
						<JAR_FILE>target/${project.build.finalName}.jar</JAR_FILE>
					</buildArgs>
				</configuration>
			</plugin>
		</plugins>
		<resources>
			<resource>
				<directory>src/main/resources</directory>
				<filtering>true</filtering>
			</resource>
		</resources>
	</build>

</project>
```

**说明**：
- **项目内依赖**：`resource-client`、`resource-sdk`、`blog-client`、`comment-sdk` 用于跨服务调用与 MQ 消息接收；`common-*` 是项目通用模块（amqp、web、tool、regex、redis）。
- **Spring Cloud Alibaba**：Nacos 服务发现与配置中心。
- **MyBatis-Plus + Druid + MySQL**：持久层与连接池。
- **Redis**：缓存与验证码存储。
- **Spring Security Crypto**：仅引入加密模块（不引入完整 Security，因为认证由网关+JWT 处理）。
- **Hutool**：工具类库，JwtUtils 中用到。
- **Caffeine**：本地缓存（可能用于 Feign 客户端负载均衡本地缓存）。
- **Hibernate Validator**：参数校验。
- **构建插件**：`spring-boot-maven-plugin` 打可执行 jar；`dockerfile-maven-plugin` 配合 Dockerfile 构建镜像。
- `<filtering>true</filtering>`：开启资源过滤，让 `@artifactId@` 这类占位符被 Maven 属性替换。

---

# 五、整体架构与调用链路总结

## 5.1 分层架构

```
┌─────────────────────────────────────────────────────────┐
│  其他微服务（blog / comment / gateway 等）                │
│      ↓ 通过 user-client (Feign) 调用                     │
└─────────────────────────────────────────────────────────┘
                          ↓
┌─────────────────────────────────────────────────────────┐
│  Controller 层（LoginController / RegisterController /   │
│                UserController / FollowController）       │
│      - 参数校验、登录态获取、HTTP 响应封装                 │
└─────────────────────────────────────────────────────────┘
                          ↓
┌─────────────────────────────────────────────────────────┐
│  Service 层（LoginService / RegisterService /            │
│              UserService / UserFollowService）           │
│      - 业务逻辑、缓存策略、事务控制、跨服务调用            │
└─────────────────────────────────────────────────────────┘
                          ↓
┌─────────────────────────────────────────────────────────┐
│  Mapper 层（UserMapper / UserSafetyMapper /              │
│              UserGeneralMapper / *ViewMapper 等）         │
│      - MyBatis-Plus CRUD + 自定义 SQL                    │
└─────────────────────────────────────────────────────────┘
                          ↓
┌─────────────────────────────────────────────────────────┐
│  MySQL（user / user_safety / user_view / user_general /  │
│         user_follow / follow_view / fans_view ...）       │
└─────────────────────────────────────────────────────────┘
```

## 5.2 关键链路

### 5.2.1 用户登录链路

```
前端 POST /login/login (username, password)
  → LoginController.loginHandle
    → LoginService.login
      → UserSafetyMapper.selectOne (按 username 查密码哈希)
      → PasswordEncoder.matches (校验密码)
      → UserViewMapper.selectById (查用户信息)
      → ResourceClient.getUniversityName (查院校名称)
    → JwtUtils.createToken (生成 JWT)
  → 响应头返回 token，Cookie 写入 schoolCode
```

### 5.2.2 用户注册链路

```
前端 POST /register/send-mail-verify (mail)
  → RegisterController.sendMailVerify
    → RegisterService.sendMailVerify
      → 校验邮箱格式 / TTL 限频 / 邮箱是否已注册
      → 生成 6 位验证码 → 存 Redis (5min TTL)
      → MessageClient.sendMail (Feign 调用资源服务发邮件)

前端 POST /register/register (UserRegisterBO)
  → RegisterController.register
    → RegisterService.register
      → 校验验证码 (Redis)
      → 检查用户名 / 手机号唯一
      → 插入 user 表（默认头像）
      → 密码 BCrypt 加密 → 插入 user_safety 表
      → 删除 Redis 验证码
      → 初始化 user_general 统计记录
      → 全程事务，任一失败回滚
```

### 5.2.3 关注/取关链路

```
前端 POST /user/follow (followId)
  → FollowController.doFollow
    → UserFollowService.follow(userId, followId)
      → 禁止关注自己
      → 查询 user_follow 是否已有记录
        - 有：翻转 status（0↔1）
        - 无：新增记录 status=1
      → 返回最新关注状态
```

### 5.2.4 博客操作 → 用户统计更新链路（异步）

```
用户在 blog-service 点赞博客
  → blog-service 发送 MQ 消息到 BLOG_TOPIC_EXCHANGE (routing key: blog.operate.like)
  → user-server BlogListener.likeAddUserGeneral 接收
    → UserGeneralMapper.updateLikeNumByUserId (authorId, +1)
  → user_general.like_num + 1

每日 02:00 定时任务对账：
  → UserGeneralScheduleTask.checkUserGeneralData
    → 补全缺失用户的 user_general 记录
    → BlogClient.getBlogUserGeneral 批量查询统计数据
    → 回写 user_general 各字段
```

## 5.3 数据表关系

```
user (用户主表)
  ├── user_safety (账号安全：密码/邮箱/手机号，1:1)
  ├── user_basic (基本信息：姓名/性别/地区，1:1)
  ├── user_education (教育经历，1:N)
  ├── user_general (创作统计：点赞/粉丝/博客数等，1:1)
  └── user_follow (关注关系，N:N 自关联)
        ├── follow_view (视图：我关注了谁 + 被关注者信息)
        └── fans_view  (视图：谁关注了我 + 粉丝信息)
user_view (视图：user 表过滤已删除)
```

## 5.4 设计亮点

1. **客户端/服务端拆分**：`user-client` 仅暴露 Feign 接口与 DTO，其他服务依赖此轻量模块即可调用，避免引入服务端实现。
2. **Feign 熔断降级**：`UserClientResolver` 提供兜底返回，提升系统容错。
3. **缓存策略**：用户信息查 Redis → DB → 回写 Redis（30min TTL）；写操作主动删缓存。
4. **逻辑删除优化**：把 `deleted` 设为用户 id 而非 1，绕开 username 唯一索引，支持同名重新注册。
5. **统计异步化**：博客点赞/评论/收藏等通过 MQ 解耦，主流程无感知；定时任务对账兜底。
6. **状态翻转关注**：用 `status` 字段而非物理删除实现关注/取关，避免并发插入重复数据。
7. **统一配置中心**：Nacos 管理 6 个共享配置，热更新生效。
8. **安全设计**：密码 BCrypt 哈希存储；DTO 仅暴露非敏感字段；修改密码/邮箱需二次验证。

---

# 六、可能改进点（仅供参考，非问题清单）

1. `JwtConfig` / `UserConfig` 使用 static 字段接收配置，不利于单元测试，可改为实例字段 + 注入。
2. `BlogListener.publishReduceUserGeneral` 的 routing key 写成 `BLOG_INSERT_KEY`，疑似 bug，应使用删除相关 key。
3. `checkMailVerify` 未删除已用验证码，存在 5 分钟内重复使用风险。
4. `UserGeneralScheduleTask` 通过 `BlogClient` 批量查询所有用户统计，用户量大时可能成为性能瓶颈，可考虑分批处理。
5. 部分日志存在拼写错误（如"不合符"、"用户od"），不影响功能但可优化。

---

> 本文档已覆盖 `user-service` 模块全部源码（Java 类 + XML + yml + Dockerfile + pom），共 47 个文件，按模块/分层组织，便于手机端随时查阅。
> 如需查阅其他服务（如 blog-service、comment-service）的代码解读，可参照本格式继续生成。