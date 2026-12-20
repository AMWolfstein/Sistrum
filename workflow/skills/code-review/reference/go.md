# Go Code Review Guide

A code review checklist based on the official Go guides, Effective Go, and community best practices.

## Quick review checklist

### Mandatory checks
- [ ] Are errors handled correctly (not ignored, with context)?
- [ ] Do goroutines have an exit mechanism (to prevent leaks)?
- [ ] Is context propagated and canceled correctly?
- [ ] Are receiver types chosen appropriately (value/pointer)?
- [ ] Is code formatted with `gofmt`?

### Frequent issues
- [ ] Loop variable capture (Go < 1.22)
- [ ] Complete nil checks
- [ ] Maps initialized before use
- [ ] Use of defer inside loops
- [ ] Variable shadowing

---

## 1. Error handling

> 📖 For general principles and cross-language examples, see the [Cross-Language Error Handling Guide](cross-cutting/error-handling-principles.md)

### 1.1 Never ignore errors

```go
// ❌ Incorrect: ignore errors
result, _ := SomeFunction()

// ✅ Correct: handle errors
result, err := SomeFunction()
if err != nil {
    return fmt.Errorf("some function failed: %w", err)
}
```

### 1.2 Error wrapping and context

```go
// ❌ Incorrect: lose context
if err != nil {
    return err
}

// ❌ Incorrect: use %v and lose the error chain
if err != nil {
    return fmt.Errorf("failed: %v", err)
}

// ✅ Correct: use %w to preserve the error chain
if err != nil {
    return fmt.Errorf("failed to process user %d: %w", userID, err)
}
```

### 1.3 Use errors.Is and errors.As

```go
// ❌ Incorrect: compare directly (cannot handle wrapped errors)
if err == sql.ErrNoRows {
    // ...
}

// ✅ Correct: use errors.Is (supports error chains)
if errors.Is(err, sql.ErrNoRows) {
    return nil, ErrNotFound
}

// ✅ Correct: use errors.As to extract a specific type
var pathErr *os.PathError
if errors.As(err, &pathErr) {
    log.Printf("path error: %s", pathErr.Path)
}
```

### 1.4 Custom error types

```go
// ✅ Recommended: define sentinel errors
var (
    ErrNotFound     = errors.New("not found")
    ErrUnauthorized = errors.New("unauthorized")
)

// ✅ Recommended: custom errors with context
type ValidationError struct {
    Field   string
    Message string
}

func (e *ValidationError) Error() string {
    return fmt.Sprintf("validation error on %s: %s", e.Field, e.Message)
}
```

### 1.5 Handle each error only once

```go
// ❌ Incorrect: both log and return (duplicate handling)
if err != nil {
    log.Printf("error: %v", err)
    return err
}

// ✅ Correct: return only and let the caller decide
if err != nil {
    return fmt.Errorf("operation failed: %w", err)
}

// ✅ Alternatively: log and handle only (do not return)
if err != nil {
    log.Printf("non-critical error: %v", err)
    // Continue with fallback logic
}
```

---

## 2. Concurrency and goroutines

> 📖 For general concurrency patterns and cross-language examples, see the [Cross-Language Async and Concurrency Guide](cross-cutting/async-concurrency-patterns.md)

### 2.1 Prevent goroutine leaks

```go
// ❌ Incorrect: goroutine can never exit
func bad() {
    ch := make(chan int)
    go func() {
        val := <-ch // Blocks forever; nobody sends
        fmt.Println(val)
    }()
    // Function returns, leaking the goroutine
}

// ✅ Correct: use context or a done channel
func good(ctx context.Context) {
    ch := make(chan int)
    go func() {
        select {
        case val := <-ch:
            fmt.Println(val)
        case <-ctx.Done():
            return // Exit gracefully
        }
    }()
}
```

### 2.2 Channel usage guidelines

```go
// ❌ Incorrect: send to nil channel (blocks forever)
var ch chan int
ch <- 1 // Blocks forever

// ❌ Incorrect: send to a closed channel (panic)
close(ch)
ch <- 1 // panic!

// ✅ Correct: the sender closes the channel
func producer(ch chan<- int) {
    defer close(ch) // The sender is responsible for closing
    for i := 0; i < 10; i++ {
        ch <- i
    }
}

// ✅ Correct: the receiver detects closure
for val := range ch {
    process(val)
}
// Alternatively
val, ok := <-ch
if !ok {
    // Channel is closed
}
```

### 2.3 Use sync.WaitGroup

```go
// ❌ Incorrect: Add inside the goroutine
var wg sync.WaitGroup
for i := 0; i < 10; i++ {
    go func() {
        wg.Add(1) // Race condition!
        defer wg.Done()
        work()
    }()
}
wg.Wait()

// ✅ Correct: Add before launching the goroutine
var wg sync.WaitGroup
for i := 0; i < 10; i++ {
    wg.Add(1)
    go func() {
        defer wg.Done()
        work()
    }()
}
wg.Wait()
```

### 2.4 Avoid capturing loop variables (Go < 1.22)

```go
// ❌ Incorrect (Go < 1.22): capture the loop variable
for _, item := range items {
    go func() {
        process(item) // All goroutines may use the same item
    }()
}

// ✅ Correct: pass it as a parameter
for _, item := range items {
    go func(it Item) {
        process(it)
    }(item)
}

// ✅ Go 1.22+: default behavior is fixed; each iteration creates a new variable
```

### 2.5 Worker pool pattern

```go
// ✅ Recommended: limit concurrency
func processWithWorkerPool(ctx context.Context, items []Item, workers int) error {
    jobs := make(chan Item, len(items))
    results := make(chan error, len(items))

    // Start workers
    for w := 0; w < workers; w++ {
        go func() {
            for item := range jobs {
                results <- process(item)
            }
        }()
    }

    // Send tasks
    for _, item := range items {
        jobs <- item
    }
    close(jobs)

    // Collect results
    for range items {
        if err := <-results; err != nil {
            return err
        }
    }
    return nil
}
```

---

## 3. Context usage

### 3.1 Context as the first parameter

```go
// ❌ Incorrect: context is not the first parameter
func Process(data []byte, ctx context.Context) error

// ❌ Incorrect: context is stored in a struct
type Service struct {
    ctx context.Context // Do not do this!
}

// ✅ Correct: context is the first parameter, named ctx
func Process(ctx context.Context, data []byte) error
```

### 3.2 Propagate context instead of creating a new root context

```go
// ❌ Incorrect: create a new root context in the call chain
func middleware(next http.Handler) http.Handler {
    return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
        ctx := context.Background() // Loses the request context!
        process(ctx)
        next.ServeHTTP(w, r)
    })
}

// ✅ Correct: obtain context from the request and propagate it
func middleware(next http.Handler) http.Handler {
    return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
        ctx := r.Context()
        ctx = context.WithValue(ctx, key, value)
        process(ctx)
        next.ServeHTTP(w, r.WithContext(ctx))
    })
}
```

### 3.3 Always call the cancel function

```go
// ❌ Incorrect: cancel is not called
ctx, cancel := context.WithTimeout(parentCtx, 5*time.Second)
// Missing cancel() call may leak resources

// ✅ Correct: use defer to ensure the call
ctx, cancel := context.WithTimeout(parentCtx, 5*time.Second)
defer cancel() // Call even if the timeout expires
```

### 3.4 Respond to context cancellation

```go
// ✅ Recommended: check context in long-running operations
func LongRunningTask(ctx context.Context) error {
    for {
        select {
        case <-ctx.Done():
            return ctx.Err() // Returns context.Canceled or context.DeadlineExceeded
        default:
            // Perform a small unit of work
            if err := doChunk(); err != nil {
                return err
            }
        }
    }
}
```

### 3.5 Distinguish cancellation causes

```go
// ✅ Distinguish cancellation causes using ctx.Err()
if err := ctx.Err(); err != nil {
    switch {
    case errors.Is(err, context.Canceled):
        log.Println("operation was canceled")
    case errors.Is(err, context.DeadlineExceeded):
        log.Println("operation timed out")
    }
    return err
}
```

---

## 4. Interface design

### 4.1 Accept interfaces, return structs

```go
// ❌ Not recommended: accept a concrete type
func SaveUser(db *sql.DB, user User) error

// ✅ Recommended: accept an interface (decoupled and testable)
type UserStore interface {
    Save(ctx context.Context, user User) error
}

func SaveUser(store UserStore, user User) error

// ❌ Not recommended: return an interface
func NewUserService() UserServiceInterface

// ✅ Recommended: return a concrete type
func NewUserService(store UserStore) *UserService
```

### 4.2 Define interfaces at the consumer

```go
// ❌ Not recommended: define interfaces in the implementation package
// package database
type Database interface {
    Query(ctx context.Context, query string) ([]Row, error)
    // ... 20 methods
}

// ✅ Recommended: define the minimal required interface in the consumer package
// package userservice
type UserQuerier interface {
    QueryUsers(ctx context.Context, filter Filter) ([]User, error)
}
```

### 4.3 Keep interfaces small and focused

```go
// ❌ Not recommended: large, all-purpose interface
type Repository interface {
    GetUser(id int) (*User, error)
    CreateUser(u *User) error
    UpdateUser(u *User) error
    DeleteUser(id int) error
    GetOrder(id int) (*Order, error)
    CreateOrder(o *Order) error
    // ... More methods
}

// ✅ Recommended: small, focused interfaces
type UserReader interface {
    GetUser(ctx context.Context, id int) (*User, error)
}

type UserWriter interface {
    CreateUser(ctx context.Context, u *User) error
    UpdateUser(ctx context.Context, u *User) error
}

// Compose interfaces
type UserRepository interface {
    UserReader
    UserWriter
}
```

### 4.4 Avoid overusing empty interfaces

```go
// ❌ Not recommended: overuse interface{}
func Process(data interface{}) interface{}

// ✅ Recommended: use generics (Go 1.18+)
func Process[T any](data T) T

// ✅ Recommended: define specific interfaces
type Processor interface {
    Process() Result
}
```

---

## 5. Receiver type selection

### 5.1 When to use pointer receivers

```go
// ✅ When the receiver must be modified
func (u *User) SetName(name string) {
    u.Name = name
}

// ✅ When the receiver contains synchronization primitives such as sync.Mutex
type SafeCounter struct {
    mu    sync.Mutex
    count int
}

func (c *SafeCounter) Inc() {
    c.mu.Lock()
    defer c.mu.Unlock()
    c.count++
}

// ✅ When the receiver is a large struct (avoid copying overhead)
type LargeStruct struct {
    Data [1024]byte
    // ...
}

func (l *LargeStruct) Process() { /* ... */ }
```

### 5.2 When to use value receivers

```go
// ✅ When the receiver is a small immutable struct
type Point struct {
    X, Y float64
}

func (p Point) Distance(other Point) float64 {
    return math.Sqrt(math.Pow(p.X-other.X, 2) + math.Pow(p.Y-other.Y, 2))
}

// ✅ When the receiver is an alias of a basic type
type Counter int

func (c Counter) String() string {
    return fmt.Sprintf("%d", c)
}

// ✅ When the receiver is a map, func, or chan (already reference-like types)
type StringSet map[string]struct{}

func (s StringSet) Contains(key string) bool {
    _, ok := s[key]
    return ok
}
```

### 5.3 Consistency principle

```go
// ❌ Not recommended: mix receiver types
func (u User) GetName() string   // Value receiver
func (u *User) SetName(n string) // Pointer receiver

// ✅ Recommended: if any method needs a pointer receiver, use pointers for all
func (u *User) GetName() string { return u.Name }
func (u *User) SetName(n string) { u.Name = n }
```

---

## 6. Performance optimization

### 6.1 Preallocate slices

```go
// ❌ Not recommended: dynamic growth
var result []int
for i := 0; i < 10000; i++ {
    result = append(result, i) // Repeated allocation and copying
}

// ✅ Recommended: preallocate known capacity
result := make([]int, 0, 10000)
for i := 0; i < 10000; i++ {
    result = append(result, i)
}

// ✅ Or initialize directly
result := make([]int, 10000)
for i := 0; i < 10000; i++ {
    result[i] = i
}
```

### 6.2 Avoid unnecessary heap allocations

```go
// ❌ May escape to the heap
func NewUser() *User {
    return &User{} // Escapes to the heap
}

// ✅ Consider returning a value (if applicable)
func NewUser() User {
    return User{} // May be allocated on the stack
}

// Check escape analysis
// go build -gcflags '-m -m' ./...
```

### 6.3 Reuse objects with sync.Pool

```go
// ✅ Recommended: use sync.Pool for frequently created/destroyed objects
var bufferPool = sync.Pool{
    New: func() interface{} {
        return new(bytes.Buffer)
    },
}

func ProcessData(data []byte) string {
    buf := bufferPool.Get().(*bytes.Buffer)
    defer func() {
        buf.Reset()
        bufferPool.Put(buf)
    }()

    buf.Write(data)
    return buf.String()
}
```

### 6.4 String concatenation optimization

```go
// ❌ Not recommended: concatenate with + in a loop
var result string
for _, s := range strings {
    result += s // Creates a new string each time
}

// ✅ Recommended: use strings.Builder
var builder strings.Builder
for _, s := range strings {
    builder.WriteString(s)
}
result := builder.String()

// ✅ Or use strings.Join
result := strings.Join(strings, "")
```

### 6.5 Avoid interface{} conversion overhead

```go
// ❌ Use interface{} on a hot path
func process(data interface{}) {
    switch v := data.(type) { // Type assertion incurs overhead
    case int:
        // ...
    }
}

// ✅ Use generics or concrete types on hot paths
func process[T int | int64 | float64](data T) {
    // Types determined at compile time, no runtime overhead
}
```

---

## 7. Testing

### 7.1 Table-driven tests

```go
// ✅ Recommended: table-driven tests
func TestAdd(t *testing.T) {
    tests := []struct {
        name     string
        a, b     int
        expected int
    }{
        {"positive numbers", 1, 2, 3},
        {"with zero", 0, 5, 5},
        {"negative numbers", -1, -2, -3},
    }

    for _, tt := range tests {
        t.Run(tt.name, func(t *testing.T) {
            result := Add(tt.a, tt.b)
            if result != tt.expected {
                t.Errorf("Add(%d, %d) = %d; want %d",
                    tt.a, tt.b, result, tt.expected)
            }
        })
    }
}
```

### 7.2 Parallel tests

```go
// ✅ Recommended: run independent test cases in parallel
func TestParallel(t *testing.T) {
    tests := []struct {
        name  string
        input string
    }{
        {"test1", "input1"},
        {"test2", "input2"},
    }

    for _, tt := range tests {
        tt := tt // Go < 1.22 requires a copy
        t.Run(tt.name, func(t *testing.T) {
            t.Parallel() // Mark as parallelizable
            result := Process(tt.input)
            // assertions...
        })
    }
}
```

### 7.3 Mock using interfaces

```go
// ✅ Define interfaces to facilitate testing
type EmailSender interface {
    Send(to, subject, body string) error
}

// Production implementation
type SMTPSender struct { /* ... */ }

// Test mock
type MockEmailSender struct {
    SendFunc func(to, subject, body string) error
}

func (m *MockEmailSender) Send(to, subject, body string) error {
    return m.SendFunc(to, subject, body)
}

func TestUserRegistration(t *testing.T) {
    mock := &MockEmailSender{
        SendFunc: func(to, subject, body string) error {
            if to != "test@example.com" {
                t.Errorf("unexpected recipient: %s", to)
            }
            return nil
        },
    }

    service := NewUserService(mock)
    // test...
}
```

### 7.4 Test helper functions

```go
// ✅ Mark helpers with t.Helper()
func assertEqual(t *testing.T, got, want interface{}) {
    t.Helper() // Report the caller's location on error
    if got != want {
        t.Errorf("got %v, want %v", got, want)
    }
}

// ✅ Clean up resources with t.Cleanup()
func TestWithTempFile(t *testing.T) {
    f, err := os.CreateTemp("", "test")
    if err != nil {
        t.Fatal(err)
    }
    t.Cleanup(func() {
        os.Remove(f.Name())
    })
    // test...
}
```

---

## 8. Common pitfalls

### 8.1 Nil Slice vs Empty Slice

```go
var nilSlice []int     // nil, len=0, cap=0
emptySlice := []int{}  // not nil, len=0, cap=0
made := make([]int, 0) // not nil, len=0, cap=0

// ✅ JSON encoding differences
json.Marshal(nilSlice)   // null
json.Marshal(emptySlice) // []

// ✅ Recommended: initialize explicitly when an empty JSON array is required
if slice == nil {
    slice = []int{}
}
```

### 8.2 Map initialization

```go
// ❌ Incorrect: uninitialized map
var m map[string]int
m["key"] = 1 // panic: assignment to entry in nil map

// ✅ Correct: initialize with make
m := make(map[string]int)
m["key"] = 1

// ✅ Or use a literal
m := map[string]int{}
```

### 8.3 Defer inside loops

```go
// ❌ Potential issue: defer executes only when the function ends
func processFiles(files []string) error {
    for _, file := range files {
        f, err := os.Open(file)
        if err != nil {
            return err
        }
        defer f.Close() // All files close only when the function ends!
        // process...
    }
    return nil
}

// ✅ Correct: use a closure or extract a function
func processFiles(files []string) error {
    for _, file := range files {
        if err := processFile(file); err != nil {
            return err
        }
    }
    return nil
}

func processFile(file string) error {
    f, err := os.Open(file)
    if err != nil {
        return err
    }
    defer f.Close()
    // process...
    return nil
}
```

### 8.4 Shared slice backing arrays

```go
// ❌ Potential issue: slices share a backing array
original := []int{1, 2, 3, 4, 5}
slice := original[1:3] // [2, 3]
slice[0] = 100         // Modifies original!
// original becomes [1, 100, 3, 4, 5]

// ✅ Correct: explicitly copy when an independent copy is needed
slice := make([]int, 2)
copy(slice, original[1:3])
slice[0] = 100 // Does not affect original
```

### 8.5 Substring memory retention

```go
// ❌ Potential issue: substring retains entire backing array
func getPrefix(s string) string {
    return s[:10] // Still references the entire backing array of s
}

// ✅ Correct: create an independent copy (Go 1.18+)
func getPrefix(s string) string {
    return strings.Clone(s[:10])
}

// ✅ Before Go 1.18
func getPrefix(s string) string {
    return string([]byte(s[:10]))
}
```

### 8.6 Interface nil pitfall

```go
// ❌ Pitfall: checking interface for nil
type MyError struct{}
func (e *MyError) Error() string { return "error" }

func returnsError() error {
    var e *MyError = nil
    return e // Returned error is not nil!
}

func main() {
    err := returnsError()
    if err != nil { // true! interface{type: *MyError, value: nil}
        fmt.Println("error:", err)
    }
}

// ✅ Correct: explicitly return nil
func returnsError() error {
    var e *MyError = nil
    if e == nil {
        return nil // Explicitly return nil
    }
    return e
}
```

### 8.7 Time comparisons

```go
// ❌ Not recommended: compare time.Time directly with ==
if t1 == t2 { // May fail due to monotonic clock differences
    // ...
}

// ✅ Recommended: use the Equal method
if t1.Equal(t2) {
    // ...
}

// ✅ Compare time ranges
if t1.Before(t2) || t1.After(t2) {
    // ...
}
```

---

## 9. Code organization

### 9.1 Package naming

```go
// ❌ Not recommended
package common   // Too broad
package utils    // Too broad
package helpers  // Too broad
package models   // Grouped by type

// ✅ Recommended: name by functionality
package user     // User-related functionality
package order    // Order-related functionality
package postgres // PostgreSQL implementation
```

### 9.2 Avoid circular dependencies

```go
// ❌ Circular dependency
// package a imports package b
// package b imports package a

// ✅ Solution 1: extract shared types into an independent package
// package types (shared types)
// package a imports types
// package b imports types

// ✅ Solution 2: decouple with interfaces
// package a defines the interface
// package b implements the interface
```

### 9.3 Exported identifier guidelines

```go
// ✅ Export only necessary identifiers
type UserService struct {
    db *sql.DB // Private
}

func (s *UserService) GetUser(id int) (*User, error) // Public
func (s *UserService) validate(u *User) error         // Private

// ✅ Restrict access through internal packages
// internal/database/... can only be imported by code in the same project
```

---

## 10. Tools and checks

### 10.1 Required tools

```bash
# Formatting (mandatory)
gofmt -w .
goimports -w .

# Static analysis
go vet ./...

# Race detection
go test -race ./...

# Escape analysis
go build -gcflags '-m -m' ./...
```

### 10.2 Recommended linter

```bash
# golangci-lint (integrates multiple linters)
golangci-lint run

# Common checks
# - errcheck: checks for unhandled errors
# - gosec: security checks
# - ineffassign: ineffectual assignments
# - staticcheck: static analysis
# - unused: unused code
```

### 10.3 Benchmark tests

```go
// ✅ Performance benchmarks
func BenchmarkProcess(b *testing.B) {
    data := prepareData()
    b.ResetTimer() // Reset the timer

    for i := 0; i < b.N; i++ {
        Process(data)
    }
}

// Run benchmark
// go test -bench=. -benchmem ./...
```

---

## Reference resources

- [Effective Go](https://go.dev/doc/effective_go)
- [Go Code Review Comments](https://go.dev/wiki/CodeReviewComments)
- [Go Common Mistakes](https://go.dev/wiki/CommonMistakes)
- [100 Go Mistakes](https://100go.co/)
- [Go Proverbs](https://go-proverbs.github.io/)
- [Uber Go Style Guide](https://github.com/uber-go/guide/blob/master/style.md)
