# Error Handling Principles — Cross-Language Guide

> This document covers core error handling principles, common anti-patterns, error hierarchy design, and logging best practices. Each principle includes cross-language code examples.

## Contents

- [Core principles](#core-principles)
- [Anti-patterns](#anti-patterns)
- [Error hierarchy design](#error-hierarchy-design)
- [Logging best practices](#logging-best-practices)
- [Cross-language code examples](#cross-language-code-examples)
- [Review Checklist](#review-checklist)

---

## Core principles

### Principle 1: Do not swallow errors

Every error must be handled: propagate it, log it, or convert it to a more meaningful error. **Never** silently ignore it.

```
// Pseudocode
result = risky_operation()
if error:
    // Do one of the following:
    //   1. return error to caller (propagate)
    //   2. log + return fallback (degrade gracefully)
    //   3. panic/crash (when unrecoverable)
```

### Principle 2: Add context

Error messages should include the **operation description** and **key parameters**, so developers can locate the issue without reading the call chain.

```
// ❌ No context
"failed"

// ✅ With context
"failed to process order #12345: payment gateway timeout after 30s"
```

### Principle 3: Use specific types

Distinguish failure causes with error types so callers can handle different failure scenarios precisely.

```
// ❌ Generic error
throw new Error("something went wrong")

// ✅ Specific type
throw new OrderNotFoundError(orderId)
throw new PaymentTimeoutException(gatewayName, timeoutMs)
```

### Principle 4: Fail Fast

Validate preconditions before starting the operation and fail early. This prevents inconsistent state caused by discovering errors after partial execution.

```
// ❌ Discover invalid parameters halfway through execution
def process(data, config):
    result = expensive_computation(data)  # Already spent 5 seconds
    if not config.valid:
        raise ValueError("invalid config")  # 5 seconds wasted

// ✅ Validate first
def process(data, config):
    if not config.valid:
        raise ValueError("invalid config")
    result = expensive_computation(data)
```

### Principle 5: Handle errors only once

Do not handle the same error at every level (logging, returning, and wrapping it). Choose an approach and let the caller decide how to handle it.

```
// ❌ Both log and return (duplicate handling)
if err:
    log.error("failed: %s", err)
    return err

// ✅ Wrap and return only; let the top level handle it centrally
if err:
    return wrap_error("operation failed", err)
```

---

## Anti-patterns

### Anti-pattern 1: Empty catch blocks

```python
# ❌ Python: empty except swallows all exceptions (including KeyboardInterrupt)
try:
    result = risky()
except:
    pass

# ❌ Java: empty catch swallows exceptions
try {
    result = risky();
} catch (Exception e) {
    // Do nothing
}

# ❌ Go: ignore error
result, _ := risky()

# ❌ Rust: unwrap() in production code
let result = risky().unwrap();  // panic on error
```

### Anti-pattern 2: Overly broad catch

```python
# ❌ Catch all exceptions, unable to distinguish failure types
try:
    result = risky()
except Exception as e:
    logger.error(f"failed: {e}")

# ✅ Catch specific exceptions
try:
    result = risky()
except ConnectionError as e:
    logger.warning(f"network issue, retrying: {e}")
    result = retry(risky)
except ValueError as e:
    logger.error(f"bad input: {e}")
    raise
```

### Anti-pattern 3: Losing the original exception

```python
# ❌ Original exception stack and information lost
try:
    result = external_api.call()
except APIError as e:
    raise RuntimeError("API failed")  # Cause lost

# ✅ Preserve the exception chain
try:
    result = external_api.call()
except APIError as e:
    raise RuntimeError("API failed") from e
```

```java
// ❌ Original exception lost
catch (IOException e) {
    throw new ServiceException("IO failed");
}

// ✅ Preserve the cause
catch (IOException e) {
    throw new ServiceException("IO failed", e);
}
```

### Anti-pattern 4: Using exceptions for control flow

```python
# ❌ Exceptions for normal control flow (slow and unclear)
try:
    user = users[name]
except KeyError:
    user = create_default_user(name)

# ✅ Explicit check
user = users.get(name) or create_default_user(name)
```

```go
// ❌ Go: panic for control flow
func getUser(id int) User {
    if id <= 0 {
        panic("invalid id")
    }
}

// ✅ Go: return error
func getUser(id int) (User, error) {
    if id <= 0 {
        return User{}, fmt.Errorf("invalid user id: %d", id)
    }
}
```

### Anti-pattern 5: Ignoring return values

```csharp
// ❌ Ignore returned bool/Result
dict.TryGetValue("key", out var value);
// value may be the default, but execution continues as if successful

// ✅ Check the return value
if (!dict.TryGetValue("key", out var value))
{
    throw new KeyNotFoundException("key not found");
}
```

---

## Error hierarchy design

### Three-layer error architecture

```
┌─────────────────────────────────────────────────┐
│ Application Errors (application level)             │
│   - AppError / ServiceError                      │
│   - Global handler catches and returns friendly responses │
├─────────────────────────────────────────────────┤
│ Module Errors (module level)                       │
│   - PaymentError, AuthError, ValidationError     │
│   - Each business module defines its own error types │
├─────────────────────────────────────────────────┤
│ Infrastructure Errors (infrastructure level)       │
│   - IOError, NetworkError, DatabaseError         │
│   - Low-level OS, network, and database errors     │
└─────────────────────────────────────────────────┘
```

### Design rules

1. **Module-level errors inherit from an application-level base class**, enabling global catch
2. **Infrastructure errors are converted to module-level errors at module boundaries**, without exposing them upstream
3. **Each error type includes sufficient context** for debugging (ID, timestamp, operation name)

### Example hierarchy (Python)

```python
class AppError(Exception):
    """Application base exception"""
    pass

class PaymentError(AppError):
    """Payment module error"""
    def __init__(self, order_id: str, reason: str):
        self.order_id = order_id
        super().__init__(f"payment failed for order {order_id}: {reason}")

class PaymentGatewayTimeout(PaymentError):
    """Payment gateway timeout"""
    def __init__(self, order_id: str, gateway: str, timeout_ms: int):
        self.gateway = gateway
        self.timeout_ms = timeout_ms
        super().__init__(order_id, f"gateway {gateway} timed out after {timeout_ms}ms")
```

### Example hierarchy (Java)

```java
public class AppException extends RuntimeException {
    private final String errorCode;
    public AppException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }
}

public class OrderNotFoundException extends AppException {
    public OrderNotFoundException(Long orderId) {
        super("ORDER_NOT_FOUND", "Order " + orderId + " not found", null);
    }
}
```

---

## Logging best practices

### Choosing log levels

| Level | When to use | Example |
|------|---------|------|
| **ERROR** | Failure requiring human intervention | Payment failure, data inconsistency |
| **WARN** | Recoverable exception | Successful retry, graceful degradation |
| **INFO** | Normal business event | Order creation, user login |
| **DEBUG** | Debugging information | Function arguments, intermediate state |

### Log format

```
// ❌ No structured information
log.error("failed to process")

// ✅ Structured information + context
log.error("payment_failed", {
    "order_id": "12345",
    "gateway": "stripe",
    "error_code": "card_declined",
    "amount": 99.99,
    "duration_ms": 2340
})
```

### Log security

- **Do not log sensitive information**: passwords, tokens, PII, full credit card numbers
- **Mask sensitive data**: `email: a***@example.com`
- **Prevent log injection**: escape user input to prevent forged log lines

---

## Cross-language code examples

### Python

```python
# ✅ Specific exception + context + exception chain
try:
    response = http_client.post(url, data=payload)
    response.raise_for_status()
except requests.ConnectionError as e:
    raise PaymentGatewayError(f"cannot reach {gateway_name}") from e
except requests.HTTPError as e:
    if response.status_code == 429:
        raise RateLimitError(f"rate limited by {gateway_name}") from e
    raise PaymentGatewayError(f"HTTP {response.status_code} from {gateway_name}") from e
```

### Java

```java
// ✅ Specific exception + context + cause chain
try {
    var response = httpClient.send(request, BodyHandlers.ofString());
    if (response.statusCode() == 404) {
        throw new OrderNotFoundException(orderId);
    }
} catch (IOException e) {
    throw new PaymentGatewayException(
        "gateway unreachable: " + gatewayUrl, e);
}
```

### Go

```go
// ✅ Error wrapping + context + %w preserves chain
result, err := client.Do(req)
if err != nil {
    return fmt.Errorf("payment gateway %s request failed: %w", gatewayName, err)
}
defer result.Body.Close()

if result.StatusCode == http.StatusNotFound {
    return fmt.Errorf("order %d not found: %w", orderID, ErrNotFound)
}
```

### Rust

```rust
// ✅ Define error types with thiserror + context
#[derive(Debug, thiserror::Error)]
enum PaymentError {
    #[error("gateway {gateway} unreachable")]
    GatewayUnreachable {
        gateway: String,
        #[source]
        source: reqwest::Error,
    },
    #[error("order {order_id} not found")]
    OrderNotFound { order_id: u64 },
}

async fn process_payment(gateway: &str, order_id: u64) -> Result<(), PaymentError> {
    let response = client.post(url)
        .send()
        .await
        .map_err(|e| PaymentError::GatewayUnreachable {
            gateway: gateway.into(),
            source: e,
        })?;
    Ok(())
}
```

### C#

```csharp
// ✅ Specific exception + context
try
{
    var response = await httpClient.PostAsync(url, content);
    response.EnsureSuccessStatusCode();
}
catch (HttpRequestException ex) when (ex.StatusCode == HttpStatusCode.NotFound)
{
    throw new OrderNotFoundException(orderId, ex);
}
catch (HttpRequestException ex)
{
    throw new PaymentGatewayException($"gateway unreachable: {url}", ex);
}
```

### Swift

```swift
// ✅ Error enum + context
enum PaymentError: Error {
    case gatewayUnreachable(name: String, underlying: Error)
    case orderNotFound(id: Int)
    case declined(reason: String)
}

func processPayment(orderId: Int) throws -> Receipt {
    guard orderId > 0 else {
        throw PaymentError.orderNotFound(id: orderId)
    }
    do {
        let response = try networkClient.post(url, body: payload)
        return try Receipt(from: response)
    } catch let error as NetworkError {
        throw PaymentError.gatewayUnreachable(name: gateway, underlying: error)
    }
}
```

### TypeScript

```typescript
// ✅ Custom error class + context
class PaymentError extends Error {
    constructor(
        message: string,
        public readonly orderId: string,
        public readonly gateway: string,
        public readonly cause?: Error,
    ) {
        super(message);
        this.name = 'PaymentError';
    }
}

async function processPayment(orderId: string): Promise<Receipt> {
    try {
        const response = await fetch(url, { method: 'POST', body: payload });
        if (!response.ok) {
            throw new PaymentError(
                `gateway returned ${response.status}`,
                orderId,
                gatewayName,
            );
        }
        return await response.json();
    } catch (err) {
        if (err instanceof TypeError) {
            throw new PaymentError('gateway unreachable', orderId, gatewayName, err);
        }
        throw err;
    }
}
```

---

## Review Checklist

### Core checks
- [ ] No empty catch blocks or silently ignored errors
- [ ] Error messages include operation description and key parameters
- [ ] Specific error types used (not generic Error/Exception)
- [ ] Exception chains preserved (from / cause / %w)
- [ ] Preconditions validated before operation begins (fail fast)

### Architecture checks
- [ ] Clear error hierarchy defined (application/module/infrastructure)
- [ ] Global exception handler catches unhandled errors
- [ ] API boundaries convert internal errors into appropriate HTTP status codes

### Logging checks
- [ ] Error logs include structured context
- [ ] No sensitive information logged (passwords, tokens, PII)
- [ ] Log levels used correctly (ERROR vs WARN vs INFO)

### Language-specific checks
- [ ] Go: errors not ignored, wrapped with `%w`
- [ ] Python: catch specific exceptions, preserve chain with `from`
- [ ] Java: exceptions have a cause and use specific types
- [ ] Rust: propagate with `?`, use custom Error types
- [ ] C#: when filters, specific exception types
- [ ] Swift: do-catch, Result for deferred handling
