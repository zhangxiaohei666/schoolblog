# Controller 层方法参数注解使用总结

## 一、参数绑定注解选择

| 注解 | 适用场景 | 是否必需 | 示例 |
|---|---|---|---|
| **无注解** | 表单提交的简单类型 | — | `String username` |
| **无注解** | 表单提交的复杂对象（有 setter） | — | `UserRegisterBO bo` |
| `@RequestParam` | 集合类型 List/Set | ✅ 必须加 | `@RequestParam List<Integer> ids` |
| `@RequestBody` | JSON 请求体 | ✅ 必须加 | `@RequestBody UserDTO dto` |
| `@PathVariable` | URL 路径参数 | ✅ 必须加 | `/user/{id}` → `@PathVariable Integer id` |
| `@RequestHeader` | 取请求头 | 可选 | `@RequestHeader("token") String token` |
| `@CookieValue` | 取 Cookie | 可选 | `@CookieValue("JSESSIONID") String sid` |
| `@RequestParam` | 显式指定参数名 | 可选 | `@RequestParam("uid") Integer userId` |

---

## 二、表单提交规则（项目约定，不传 JSON）

```
前端 qs.stringify() → application/x-www-form-urlencoded
```

```java
// ✅ 简单类型 → 不加注解
public void method(String username, Integer id)

// ✅ 复杂对象（BO）→ 不加注解，Spring 自动按字段名绑定
public void method(UserRegisterBO bo)
// Spring 收到 username=stick&password=123
// → bo.setUsername("stick"), bo.setPassword("123")

// ✅ 集合类型 → 必须加 @RequestParam
public void method(@RequestParam List<Integer> userIdList)
// 前端传 userIdList=1&userIdList=2&userIdList=3

// ❌ 如果前端传 JSON → 必须加 @RequestBody
public void method(@RequestBody UserRegisterBO bo)
```

---

## 三、校验注解使用

```java
@RestController
@RequestMapping("/xxx")
@Validated                    // ① 类级别：开启方法参数的校验
public class XxxController {

    // ② 简单类型 + @NotNull → 由类上的 @Validated 触发校验
    public void method(@NotNull String username, @NotNull Integer id)

    // ③ 复杂对象 + @Validated → 触发对象字段上的校验注解
    public void method(@Validated UserRegisterBO bo)
    // UserRegisterBO 里：@NotNull String username, @Pattern String mail ...
    // 校验失败 → BindException → DefaultExceptionAdvice → RestResult(code=402)
}
```

---

## 四、对象分层与使用位置

| 分层 | 使用位置 | 说明 |
|---|---|---|
| **BO** | Controller → Service | 封装请求参数 + 校验注解 |
| **DTO** | Feign Client / MQ | 跨服务传输 |
| **VO** | Controller 返回 | 定制给前端的展示结构 |
| **Entity** | Mapper → DB | 映射数据库表 |
| **View** | Mapper → DB（查询） | 映射数据库视图，自动拼接 URL |

---

## 五、常用 HTTP 方法映射

```java
@GetMapping     // 查询
@PostMapping    // 新增
@PutMapping     // 全量更新
@DeleteMapping  // 删除
@PatchMapping   // 部分更新
```

---

## 六、参数注入方式

```java
// 方式一：方法参数（最常用）
public void method(HttpServletRequest request, HttpSession session)

// 方式二：@Resource 注入（LoginController 的做法）
@Resource
private HttpServletResponse response;

// 方式三：RequestContextHolder（工具类/Service 层）
ServletRequestAttributes attrs =
    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
HttpServletRequest request = attrs.getRequest();
```

---

## 七、一句话速记

```
简单类型和复杂对象 → 不加注解（表单提交）
集合类型 → @RequestParam
JSON → @RequestBody
路径参数 → @PathVariable

项目使用表单提交，所以不需要 @RequestBody
```
