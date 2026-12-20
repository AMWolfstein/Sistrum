# Asynchronous and Concurrency Patterns — Cross-Language Guide

> This document covers concurrency model comparisons, common pitfalls, cross-language best practices, and structured concurrency patterns.

## Contents

- [Concurrency model comparison](#concurrency-model-comparison)
- [Common pitfalls](#common-pitfalls)
- [Best practices](#best-practices)
- [Cross-language code examples](#cross-language-code-examples)
- [Review Checklist](#review-checklist)

---

## Concurrency model comparison

| Model | Language | Core concept | Advantages | Disadvantages |
|------|------|----------|------|------|
| **Goroutines + Channels** | Go | Lightweight coroutines + CSP communication | Minimal syntax, low overhead | Manual cancellation propagation |
| **async/await + Event Loop** | Python, TypeScript | Single-threaded cooperative multitasking | No locks, easy to reason about | Must not block event loop |
| **async/await + Tokio** | Rust | Futures + runtime scheduling | Zero-cost abstraction, compile-time safety | Steep learning curve |
| **Coroutines + Flow** | Kotlin | Suspending functions + structured concurrency | Automatic cancellation, lifecycle binding | Complex dispatcher selection |
| **async/await + Actors** | Swift | Structured concurrency + actor isolation | Compile-time data race checks | Swift 6 migration cost |
| **async/await + TPL** | C# | Task + thread pool | Mature ecosystem, ConfigureAwait | Implicit thread switching |
| **Threads + Mutexes** | C++, Java, all | OS threads + shared memory | True parallelism | Complex lock management, deadlock risk |

### When to choose what

```
I/O intensive (network, database, files):
  → async/await（Python, TS, Rust, Swift, C#）
  → goroutines（Go）
  → coroutines（Kotlin）

CPU intensive (computation, image processing):
  → Thread pool (Java, C++, C#)
  → multiprocessing（Python）
  → spawn_blocking（Rust tokio）
  → Dispatchers.Default（Kotlin）

Mixed workload:
  → async + spawn_blocking（Rust）
  → async + run_in_executor（Python）
  → goroutines + sync.Mutex（Go）
```

---

## Common pitfalls

### Pitfall 1: Race Condition

Multiple concurrent tasks read and write shared state; the result depends on execution order.

```
// General pseudocode
counter = 0

task1: counter += 1   // Read counter=0, write counter=1
task2: counter += 1   // Read counter=0, write counter=1
// Expected counter=2, actual counter=1
```

**Solution**: mutexes, atomic operations, or encapsulate shared state in an Actor.

### Pitfall 2: Deadlock

Two or more tasks wait for locks held by each other.

```
task1: lock(A); lock(B);  // Hold A, wait for B
task2: lock(B); lock(A);  // Hold B, wait for A
// Both wait forever
```

**Solutions**:
- Consistent lock acquisition order
- Locks with timeouts (tryLock with timeout)
- Avoid nested locks

### Pitfall 3: Starvation

Low-priority tasks never get an opportunity to execute.

```
// High-priority tasks keep arriving; low-priority tasks remain queued forever
```

**Solutions**: fair locks, priority task queues, limit concurrency.

### Pitfall 4: Goroutine / Task leaks

Start concurrent tasks without ensuring they exit.

```go
// ❌ Go: goroutine leak
func process() {
    ch := make(chan int)
    go func() {
        result := <-ch  // If nobody sends, goroutine blocks forever
    }()
    // Function returns, but goroutine is still waiting
}
```

```python
# ❌ Python: Task leak
async def process():
    task = asyncio.create_task(long_running())
    # Function returns, but task is still running
```

**Solutions**: context/done channel (Go), TaskGroup (Python), structured concurrency (Kotlin/Swift).

### Pitfall 5: Blocking in an asynchronous context

```python
# ❌ Python: synchronous I/O in async function blocks event loop
async def handle():
    result = requests.get(url)  # Blocking! Entire event loop stalls
    return result

# ✅ Use asynchronous I/O or move blocking operations to a thread pool
async def handle():
    result = await aiohttp.get(url)  # Non-blocking
    return result

# Or move synchronous code to a thread pool
async def handle():
    result = await asyncio.to_thread(requests.get, url)
    return result
```

```rust
// ❌ Rust: blocking in an async function
async fn handle() {
    let result = std::fs::read_to_string("large.txt");  // Blocks Tokio runtime
}

// ✅ Use spawn_blocking
async fn handle() {
    let result = tokio::task::spawn_blocking(|| {
        std::fs::read_to_string("large.txt")
    }).await?;
}
```

---

## Best practices

### 1. Structured concurrency

Bind concurrent task lifetimes to the scope that creates them. When a parent task is cancelled, child tasks are automatically cancelled.

```kotlin
// ✅ Kotlin: coroutineScope ensures all child coroutines finish at scope exit
suspend fun processItems(items: List<Item>) = coroutineScope {
    items.forEach { item ->
        launch { processItem(item) }  // Child coroutine
    }
    // Wait for all child coroutines to finish at scope exit
}

// If processItems is cancelled, all children are automatically cancelled
```

```swift
// ✅ Swift: async let + TaskGroup
func processItems() async throws {
    async let resultA = fetchA()  // Execute concurrently
    async let resultB = fetchB()
    let combined = try await (resultA, resultB)  // Wait for both
}
```

```python
# ✅ Python 3.11+: TaskGroup
async def process_items():
    async with asyncio.TaskGroup() as tg:
        for item in items:
            tg.create_task(process_item(item))
    # Wait for all tasks to finish at TaskGroup exit
    # If one task fails, the others are automatically cancelled
```

### 2. Cancellation propagation

Ensure cancellation signals propagate correctly to every child task.

```go
// ✅ Go: context propagates cancellation
func processAll(ctx context.Context, items []Item) error {
    g, ctx := errgroup.WithContext(ctx)
    for _, item := range items {
        item := item
        g.Go(func() error {
            return processItem(ctx, item)
        })
    }
    return g.Wait()  // If any fails, context is cancelled and others receive the signal
}
```

```rust
// ✅ Rust: tokio::select! + JoinHandle
async fn process_with_timeout(item: Item) -> Result<Data> {
    tokio::select! {
        result = process(item) => result,
        _ = tokio::time::sleep(Duration::from_secs(30)) => {
            Err(anyhow!("processing timed out"))
        }
    }
}
```

### 3. Backpressure

When producers greatly outpace consumers, limit queue size to prevent memory bloat.

```go
// ✅ Go: buffered channel provides natural backpressure
func process(items <-chan Item) <-chan Result {
    results := make(chan Result, 10)  // Buffer 10 results
    go func() {
        for item := range items {
            results <- processItem(item)  // Block when buffer is full
        }
        close(results)
    }()
    return results
}
```

```kotlin
// ✅ Kotlin: Flow has built-in backpressure
fun itemsFlow(): Flow<Item> = flow {
    for (item in fetchAll()) {
        emit(item)  // Suspend when collector is not ready
    }
}
// Use buffer() to control buffering strategy
itemsFlow()
    .buffer(capacity = 10, onBufferOverflow = BufferOverflow.SUSPEND)
    .collect { process(it) }
```

### 4. Limit concurrency

Prevent resource exhaustion from starting too many tasks simultaneously.

```python
# ✅ Python: Semaphore limits concurrency
async def fetch_all(urls: list[str], max_concurrent: int = 10):
    semaphore = asyncio.Semaphore(max_concurrent)

    async def fetch_one(url: str):
        async with semaphore:
            return await aiohttp.get(url)

    return await asyncio.gather(*[fetch_one(url) for url in urls])
```

```go
// ✅ Go: errgroup + semaphore
func fetchAll(ctx context.Context, urls []string, maxConcurrent int) error {
    g, ctx := errgroup.WithContext(ctx)
    sem := make(chan struct{}, maxConcurrent)

    for _, url := range urls {
        url := url
        g.Go(func() error {
            sem <- struct{}{}        // Acquire semaphore
            defer func() { <-sem }() // Release semaphore
            return fetch(ctx, url)
        })
    }
    return g.Wait()
}
```

---

## Cross-language code examples

### Go: Goroutines + Channels + Context

```go
// ✅ Complete pattern: context cancellation + errgroup + bounded concurrency
func processBatch(ctx context.Context, items []Item) ([]Result, error) {
    g, ctx := errgroup.WithContext(ctx)
    results := make([]Result, len(items))
    sem := make(chan struct{}, 10)  // At most 10 concurrent tasks

    for i, item := range items {
        i, item := i, item
        g.Go(func() error {
            select {
            case sem <- struct{}{}:
            case <-ctx.Done():
                return ctx.Err()
            }
            defer func() { <-sem }()

            result, err := process(ctx, item)
            if err != nil {
                return fmt.Errorf("item %d: %w", i, err)
            }
            results[i] = result
            return nil
        })
    }

    if err := g.Wait(); err != nil {
        return nil, err
    }
    return results, nil
}
```

### Python: asyncio + TaskGroup

```python
# ✅ Python 3.11+: structured concurrency + bounded concurrency + timeout
import asyncio

async def process_batch(items: list[Item], max_concurrent: int = 10) -> list[Result]:
    semaphore = asyncio.Semaphore(max_concurrent)

    async def process_one(item: Item) -> Result:
        async with semaphore:
            return await process(item)

    async with asyncio.TaskGroup() as tg:
        tasks = [tg.create_task(process_one(item)) for item in items]

    return [task.result() for task in tasks]
```

### Rust: tokio + select + spawn_blocking

```rust
// ✅ Bounded concurrency + timeout + blocking operation isolation
use tokio::sync::Semaphore;
use std::sync::Arc;

async fn process_batch(items: Vec<Item>, max_concurrent: usize) -> Result<Vec<Output>> {
    let sem = Arc::new(Semaphore::new(max_concurrent));
    let mut handles = Vec::new();

    for item in items {
        let permit = sem.clone().acquire_owned().await?;
        handles.push(tokio::spawn(async move {
            let _permit = permit;  // drop on completion
            tokio::select! {
                result = process(item) => result,
                _ = tokio::time::sleep(Duration::from_secs(30)) => {
                    Err(anyhow!("timeout"))
                }
            }
        }));
    }

    let mut results = Vec::new();
    for handle in handles {
        results.push(handle.await??);
    }
    Ok(results)
}
```

### Kotlin: Coroutines + Flow + Dispatchers

```kotlin
// ✅ Structured concurrency + bounded concurrency + cancellation safety
suspend fun processBatch(items: List<Item>, maxConcurrent: Int = 10): List<Result> {
    val semaphore = Semaphore(maxConcurrent)

    return coroutineScope {
        items.map { item ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    process(item)
                }
            }
        }.awaitAll()
    }
}

// ✅ Flow: streaming + backpressure
fun itemStream(): Flow<Result> = flow {
    for (item in fetchAllItems()) {
        emit(process(item))
    }
}
    .flowOn(Dispatchers.IO)
    .buffer(capacity = 10)
    .catch { e -> logger.error("stream failed", e) }
```

### Swift: async/await + TaskGroup + Actors

```swift
// ✅ Structured concurrency + actor isolation
actor ResultCollector {
    private var results: [Result] = []
    func add(_ result: Result) { results.append(result) }
    func all() -> [Result] { results }
}

func processBatch(items: [Item], maxConcurrent: Int = 10) async throws -> [Result] {
    let collector = ResultCollector()

    try await withThrowingTaskGroup(of: Void.self) { group in
        var active = 0
        for item in items {
            if active >= maxConcurrent {
                try await group.next()
                active -= 1
            }
            group.addTask {
                let result = try await process(item)
                await collector.add(result)
            }
            active += 1
        }
    }

    return await collector.all()
}
```

### C#: async/await + SemaphoreSlim + CancellationToken

```csharp
// ✅ Bounded concurrency + cancellation + exception handling
async Task<List<Result>> ProcessBatchAsync(
    List<Item> items,
    int maxConcurrent = 10,
    CancellationToken ct = default)
{
    using var semaphore = new SemaphoreSlim(maxConcurrent);
    var tasks = items.Select(async item =>
    {
        await semaphore.WaitAsync(ct);
        try
        {
            return await ProcessAsync(item, ct);
        }
        finally
        {
            semaphore.Release();
        }
    });

    var results = await Task.WhenAll(tasks);
    return results.ToList();
}
```

### TypeScript: Worker-pool concurrency limiting

```typescript
// ✅ Worker-pool pattern: fixed number of workers compete for task queue
//    Assign results by original index to preserve input order.
async function processWithLimit<T, R>(
    items: T[],
    fn: (item: T) => Promise<R>,
    limit: number,
): Promise<R[]> {
    const results: R[] = [];
    let index = 0;

    const workers = Array.from({ length: limit }, async () => {
        while (index < items.length) {
            const i = index++;
            results[i] = await fn(items[i]);
        }
    });

    await Promise.all(workers);
    return results;
}
```

---

## Review Checklist

### Basic checks
- [ ] Concurrent tasks have explicit exit mechanisms (no leaks)
- [ ] Shared state is appropriately protected (mutex, actor, channel)
- [ ] No blocking operations in async contexts
- [ ] Cancellation propagates correctly to all child tasks

### Architecture checks
- [ ] Structured concurrency used (TaskGroup / coroutineScope / errgroup)
- [ ] Concurrency bounded (semaphore / bounded channel)
- [ ] Long-running tasks support timeouts
- [ ] Backpressure prevents memory bloat

### Performance checks
- [ ] Concurrency granularity is appropriate (neither too fine nor too coarse)
- [ ] I/O intensive uses async; CPU intensive uses threads/processes
- [ ] Lock holding time minimized
- [ ] No unnecessary await (serial execution of parallelizable operations)

### Language-specific checks
- [ ] Go: context propagation, errgroup, appropriate channel buffering
- [ ] Python: event loop not blocked, TaskGroup manages lifetimes
- [ ] Rust: spawn_blocking isolates blocking operations, select! handles timeouts
- [ ] Kotlin: coroutineScope for structured concurrency, correct Dispatchers
- [ ] Swift: @MainActor protects UI, actor isolates mutable state
- [ ] C#: CancellationToken propagation, ConfigureAwait(false) in library code
- [ ] TypeScript: Promise.all + concurrency limit, AbortController cancellation
