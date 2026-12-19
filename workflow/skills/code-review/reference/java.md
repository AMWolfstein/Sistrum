# Java Code Review Guide

Java review focus: Java 17/21 features, Spring Boot 3 best practices, concurrent programming (virtual threads), JPA performance optimization, and code maintainability.

> For Java 8 / Spring Boot 2 / `javax.*` legacy stacks, use the [Java 8 Guide](java8.md).

## Contents

- [Modern Java features (17/21+)](#modern-java-features-1721)
- [Stream API & Optional](#stream-api--optional)
- [Spring Boot best practices](#spring-boot-best-practices)
- [JPA and database performance](#jpa-and-database-performance)
- [Concurrency and virtual threads](#concurrency-and-virtual-threads)
- [Lombok usage rules](#lombok-usage-rules)
- [Exception handling](#exception-handling)
- [Testing standards](#testing-standards)
- [Review Checklist](#review-checklist)

---

## Modern Java features (17/21+)

### Record (record class)

```java
// ❌ Traditional POJO/DTO: lots of boilerplate
public class UserDto {
    private final String name;
    private final int age;

    public UserDto(String name, int age) {
        this.name = name;
        this.age = age;
    }
    // getters, equals, hashCode, toString...
}

// ✅ Use Record: concise, immutable, clear semantics
public record UserDto(String name, int age) {
    // Compact constructor for validation
    public UserDto {
        if (age < 0) throw new IllegalArgumentException("Age cannot be negative");
    }
}
```

### Switch expressions and pattern matching

```java
// ❌ Traditional Switch: easy to omit break, verbose and error-prone
String type = "";
switch (obj) {
    case Integer i: // Java 16+
        type = String.format("int %d", i);
        break;
    case String s:
        type = String.format("string %s", s);
        break;
    default:
        type = "unknown";
}

// ✅ Switch expression: no fall-through risk, requires return value
String type = switch (obj) {
    case Integer i -> "int %d".formatted(i);
    case String s  -> "string %s".formatted(s);
    case null      -> "null value"; // Java 21 handles null
    default        -> "unknown";
};
```

### Text Blocks

```java
// ❌ Concatenate SQL/JSON strings
String json = "{\n" +
              "  \"name\": \"Alice\",\n" +
              "  \"age\": 20\n" +
              "}";

// ✅ Use text blocks: what you see is what you get
String json = """
    {
      "name": "Alice",
      "age": 20
    }
    """;
```

---

## Stream API & Optional

### Avoid overusing Stream

```java
// ❌ Simple loops do not require Stream (performance overhead + poor readability)
items.stream().forEach(item -> {
    process(item);
});

// ✅ Use for-each directly for simple cases
for (var item : items) {
    process(item);
}

// ❌ Extremely complex Stream chain
List<Dto> result = list.stream()
    .filter(...)
    .map(...)
    .peek(...)
    .sorted(...)
    .collect(...); // Difficult to debug

// ✅ Split into meaningful steps
var filtered = list.stream().filter(...).toList();
// ...
```

### Correct Optional usage

```java
// ❌ Optional as parameter or field (serialization problems, increased caller complexity)
public void process(Optional<String> name) { ... }
public class User {
    private Optional<String> email; // Not recommended
}

// ✅ Optional only for return values
public Optional<User> findUser(String id) { ... }

// ❌ Use isPresent() + get() despite using Optional
Optional<User> userOpt = findUser(id);
if (userOpt.isPresent()) {
    return userOpt.get().getName();
} else {
    return "Unknown";
}

// ✅ Use functional API
return findUser(id)
    .map(User::getName)
    .orElse("Unknown");
```

---

## Spring Boot best practices

### Dependency Injection (DI)

```java
// ❌ Field injection (@Autowired)
// Disadvantages: hard to test (requires reflection), hides excessive dependencies, poor immutability
@Service
public class UserService {
    @Autowired
    private UserRepository userRepo;
}

// ✅ Constructor Injection
// Advantages: explicit dependencies, easy unit testing (Mock), fields can be final
@Service
public class UserService {
    private final UserRepository userRepo;

    public UserService(UserRepository userRepo) {
        this.userRepo = userRepo;
    }
}
// 💡 Tip: Lombok @RequiredArgsConstructor can simplify code, but beware circular dependencies
```

### Configuration management

```java
// ❌ Hardcode configuration values
@Service
public class PaymentService {
    private String apiKey = "sk_live_12345";
}

// ❌ Scatter direct @Value usage throughout code
@Value("${app.payment.api-key}")
private String apiKey;

// ✅ Type-safe configuration using @ConfigurationProperties
@ConfigurationProperties(prefix = "app.payment")
public record PaymentProperties(String apiKey, int timeout, String url) {}
```

---

## JPA and database performance

### N+1 query problem

> 📖 For general principles and cross-language solutions, see the [N+1 Query Cross-Language Guide](cross-cutting/n-plus-one-queries.md)

```java
// ❌ FetchType.EAGER or lazy loading triggered in loops
// Entity definition
@Entity
public class User {
    @OneToMany(fetch = FetchType.EAGER) // Dangerous!
    private List<Order> orders;
}

// Business code
List<User> users = userRepo.findAll(); // One SQL statement
for (User user : users) {
    // If Lazy, this triggers N SQL statements
    System.out.println(user.getOrders().size());
}

// ✅ Use @EntityGraph or JOIN FETCH
@Query("SELECT u FROM User u JOIN FETCH u.orders")
List<User> findAllWithOrders();
```

### Transaction management

```java
// ❌ Start transaction at Controller layer (holds database connection too long)
// ❌ Add @Transactional to private method (AOP does not take effect)
@Transactional
private void saveInternal() { ... }

// ✅ Add @Transactional to public Service-layer methods
// ✅ Explicitly mark read operations readOnly = true (performance optimization)
@Service
public class UserService {
    @Transactional(readOnly = true)
    public User getUser(Long id) { ... }

    @Transactional
    public void createUser(UserDto dto) { ... }
}
```

### Entity design

```java
// ❌ Use Lombok @Data in Entity
// @Data-generated equals/hashCode includes all fields and may trigger lazy loading, causing performance problems or exceptions
@Entity
@Data
public class User { ... }

// ✅ Use only @Getter, @Setter
// ✅ Customize equals/hashCode (usually based on ID)
@Entity
@Getter
@Setter
public class User {
    @Id
    private Long id;

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof User)) return false;
        return id != null && id.equals(((User) o).id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
```

---

## Concurrency and virtual threads

### Virtual threads (Java 21+)

```java
// ❌ Traditional thread pool handles large numbers of blocking I/O tasks (resource exhaustion)
ExecutorService executor = Executors.newFixedThreadPool(100);

// ✅ Use virtual threads for I/O-intensive tasks (high throughput)
// Enable in Spring Boot 3.2+: spring.threads.virtual.enabled=true
ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

// In virtual threads, blocking operations (DB queries, HTTP requests) consume almost no OS thread resources
```

### Thread safety

```java
// ❌ SimpleDateFormat is not thread-safe
private static final SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");

// ✅ Use DateTimeFormatter (Java 8+)
private static final DateTimeFormatter dtf = DateTimeFormatter.ofPattern("yyyy-MM-dd");

// ❌ HashMap may lose data in multithreaded environments (resize could loop forever in Java 7 and earlier; Java 8 fixed the loop but remains non-thread-safe)
// ✅ Use ConcurrentHashMap
Map<String, String> cache = new ConcurrentHashMap<>();
```

---

## Lombok usage rules

```java
// ❌ Overusing @Builder prevents enforcing required field validation
@Builder
public class Order {
    private String id; // Required
    private String note; // Optional
}
// Caller may omit id: Order.builder().note("hi").build();

// ✅ For key business objects, write Builder or constructor manually to ensure invariants
// Or add validation logic in build() (Lombok @Builder.Default, etc.)
```

---

## Exception handling

### Global exception handling

```java
// ❌ try-catch everywhere swallowing exceptions or merely printing logs
try {
    userService.create(user);
} catch (Exception e) {
    e.printStackTrace(); // Should not be used in production
    // return null; // Swallows exception; upper layer does not know what happened
}

// ✅ Custom exception + @ControllerAdvice (Spring Boot 3 ProblemDetail)
public class UserNotFoundException extends RuntimeException { ... }

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(UserNotFoundException.class)
    public ProblemDetail handleNotFound(UserNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }
}
```

---

## Testing standards

### Unit tests vs integration tests

```java
// ❌ Unit test depends on real database or external service
@SpringBootTest // Starts entire Context, slow
public class UserServiceTest { ... }

// ✅ Unit tests use Mockito
@ExtendWith(MockitoExtension.class)
class UserServiceTest {
    @Mock UserRepository repo;
    @InjectMocks UserService service;

    @Test
    void shouldCreateUser() { ... }
}

// ✅ Integration tests use Testcontainers
@Testcontainers
@SpringBootTest
class UserRepositoryTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15");
    // ...
}
```

---

## Review Checklist

### Fundamentals and conventions
- [ ] Follow Java 17/21 features (Switch expressions, Records, text blocks)
- [ ] Avoid obsolete classes (Date, Calendar, SimpleDateFormat)
- [ ] Do collection operations prefer Stream API or Collections methods?
- [ ] Optional used only for return values, not fields or parameters

### Spring Boot
- [ ] Constructor injection instead of @Autowired field injection
- [ ] Configuration properties use @ConfigurationProperties
- [ ] Controller has single responsibility; business logic moved into Service
- [ ] Global exception handling uses @ControllerAdvice / ProblemDetail

### Database and transactions
- [ ] Read operation transactions marked `@Transactional(readOnly = true)`
- [ ] Check for N+1 queries (EAGER fetch or loop calls)
- [ ] Entity classes do not use @Data and correctly implement equals/hashCode
- [ ] Database indexes cover query conditions

### Concurrency and performance
- [ ] Consider virtual threads for I/O-intensive tasks
- [ ] Thread-safe classes used correctly (ConcurrentHashMap vs HashMap)
- [ ] Appropriate lock granularity; avoid I/O inside locks

### Maintainability
- [ ] Key business logic has sufficient unit tests
- [ ] Appropriate logging (use Slf4j, avoid System.out)
- [ ] Magic values extracted into constants or enums
