# C# / .NET Code Review Guide

> C# / .NET 8 code review guide covering C# 12 features, asynchronous programming, EF Core performance, ASP.NET Core best practices, dependency injection, LINQ, and other core topics.

## Contents

- [C# 12 new features](#c-12-new-features)
- [Asynchronous programming](#asynchronous-programming)
- [EF Core performance](#ef-core-performance)
- [ASP.NET Core best practices](#aspnet-core-best-practices)
- [Dependency injection](#dependency-injection)
- [LINQ best practices](#linq-best-practices)
- [Review Checklist](#review-checklist)

---

## C# 12 new features

### Primary Constructors (non-record types)

```csharp
// ❌ Traditional constructor with excessive boilerplate
public class ProductService
{
    private readonly ProductDbContext _db;
    private readonly ILogger<ProductService> _logger;

    public ProductService(ProductDbContext db, ILogger<ProductService> logger)
    {
        _db = db;
        _logger = logger;
    }
}

// ✅ Primary Constructor: concise dependency injection
public class ProductService(ProductDbContext db, ILogger<ProductService> logger)
{
    public async Task<Product?> GetAsync(int id)
        => await db.Products.FindAsync(id);
}

// ⚠️ Note: primary constructor parameters are not properties and cannot be reassigned
// ⚠️ Explicitly declare fields if long-term storage is needed
public class OrderService(OrderDbContext db)
{
    private readonly OrderDbContext _db = db; // Explicit capture
}
```

### Collection Expressions

```csharp
// ❌ Traditional collection initialization
int[] nums = new int[] { 1, 2, 3 };
List<string> names = new List<string> { "alice", "bob" };

// ✅ Collection expression
int[] nums = [1, 2, 3];
List<string> names = ["alice", "bob"];
Span<char> span = ['a', 'b'];

// ✅ Spread operator
int[] merged = [..nums, 4, 5];
```

### Default Lambda Parameters

```csharp
// ❌ Overloaded lambda
var add = (int a, int b) => a + b;
var addDefault = (int a) => a + 1;

// ✅ Default parameter
var add = (int a, int b = 1) => a + b;
```

---

## Asynchronous programming

> 📖 For general concurrency patterns and cross-language examples, see the [Asynchronous and Concurrency Cross-Language Guide](cross-cutting/async-concurrency-patterns.md)

### Task.Wait() / .Result / async void are serious anti-patterns

```csharp
// ❌ Task.Wait(): deadlock risk (synchronously blocks async operation)
public ActionResult<Data> Get(int id)
{
    var data = _service.GetDataAsync(id).Result; // Deadlock!
    return Ok(data);
}

// ❌ async void: exceptions cannot be caught and crash the process
public async void HandleEvent()
{
    await _service.ProcessAsync(); // Exception crashes directly
}

// ✅ async Task: asynchronous throughout
public async Task<ActionResult<Data>> Get(int id)
{
    var data = await _service.GetDataAsync(id);
    return Ok(data);
}
```

### ConfigureAwait(false) for library code

```csharp
// ❌ Library code unnecessarily captures SynchronizationContext
public class LibraryService
{
    public async Task<string> GetDataAsync()
    {
        var response = await _httpClient.GetAsync("/api/data");
        return await response.Content.ReadAsStringAsync();
    }
}

// ✅ Library code uses ConfigureAwait(false) to avoid deadlock
public class LibraryService
{
    public async Task<string> GetDataAsync()
    {
        var response = await _httpClient.GetAsync("/api/data").ConfigureAwait(false);
        return await response.Content.ReadAsStringAsync().ConfigureAwait(false);
    }
}
```

### CancellationToken propagation

```csharp
// ❌ Discard CancellationToken
public async Task<List<User>> SearchAsync(string query)
{
    return await _db.Users.Where(u => u.Name.Contains(query)).ToListAsync();
}

// ✅ Propagate CancellationToken throughout
public async Task<List<User>> SearchAsync(string query, CancellationToken ct = default)
{
    return await _db.Users
        .Where(u => u.Name.Contains(query))
        .ToListAsync(ct);
}
```

### Async Disposal

```csharp
// ❌ Synchronously dispose async resource
public class DataClient : IDisposable
{
    public void Dispose()
    {
        _httpClient.Dispose(); // May discard ongoing requests
    }
}

// ✅ IAsyncDisposable
public class DataClient : IAsyncDisposable
{
    public async ValueTask DisposeAsync()
    {
        await _stream.DisposeAsync();
    }
}

// ✅ Caller uses await using
await using var client = new DataClient();
```

---

## EF Core performance

### N+1 query problem

> 📖 For general principles and cross-language solutions, see the [N+1 Query Cross-Language Guide](cross-cutting/n-plus-one-queries.md)

```csharp
// ❌ Classic N+1: each Blog triggers a query to fetch Posts
foreach (var blog in await context.Blogs.ToListAsync())
{
    foreach (var post in blog.Posts) // Queries database on every iteration!
    {
        Console.WriteLine(post.Title);
    }
}

// ✅ Eager Loading + projection
await foreach (var blog in context.Blogs
    .Select(b => new { b.Url, b.Posts })
    .AsAsyncEnumerable())
{
    foreach (var post in blog.Posts)
        Console.WriteLine(post.Title);
}
```

### Over-fetching (no projection)

```csharp
// ❌ Load all columns when only Url is needed
var urls = await context.Blogs.ToListAsync();

// ✅ Project only required fields
var urls = await context.Blogs
    .Select(b => b.Url)
    .ToListAsync();
```

### Missing pagination

```csharp
// ❌ Unbounded result set
var posts = await context.Posts
    .Where(p => p.Title.StartsWith("A"))
    .ToListAsync(); // Could contain a million records!

// ✅ Limit result count
var posts = await context.Posts
    .Where(p => p.Title.StartsWith("A"))
    .OrderBy(p => p.Id)
    .Skip((page - 1) * pageSize)
    .Take(pageSize)
    .ToListAsync();
```

### Cartesian Explosion (JOIN cartesian explosion)

```csharp
// ❌ Multiple Include calls create lots of duplicate data
var blogs = await context.Blogs
    .Include(b => b.Posts)
    .Include(b => b.Tags)
    .ToListAsync(); // Each row repeats Blog data

// ✅ Split queries using AsSplitQuery
var blogs = await context.Blogs
    .Include(b => b.Posts)
    .Include(b => b.Tags)
    .AsSplitQuery()
    .ToListAsync();
```

### Missing AsNoTracking for read-only scenarios

```csharp
// ❌ Tracking by default: read-only queries incur tracking overhead too
var products = await context.Products.ToListAsync();

// ✅ AsNoTracking: skip change tracking, faster and more memory-efficient
var products = await context.Products
    .AsNoTracking()
    .ToListAsync();
```

### Functions on columns prevent index usage

```csharp
// ✅ Can use index: sargable
var posts1 = await context.Posts
    .Where(p => p.Title.StartsWith("A"))
    .ToListAsync();

// ❌ Cannot use index: full table scan
var posts2 = await context.Posts
    .Where(p => p.Title.EndsWith("A"))
    .ToListAsync();

// ❌ Apply function to column: full table scan
var posts3 = await context.Posts
    .Where(p => p.Title.ToLower() == "foo")
    .ToListAsync();
```

### Synchronous vs asynchronous database access

```csharp
// ❌ Synchronous database call: blocks thread
var products = context.Products.ToList();
context.SaveChanges();

// ✅ Asynchronous database call
var products = await context.Products.ToListAsync();
await context.SaveChangesAsync();
```

---

## ASP.NET Core best practices

### HttpClient misuse

```csharp
// ❌ Create a new HttpClient per request: socket exhaustion
using var client = new HttpClient();
var response = await client.GetAsync("https://api.example.com/data");

// ✅ Inject IHttpClientFactory
public class MyService
{
    private readonly HttpClient _client;
    public MyService(HttpClient client) => _client = client; // Injected from factory
}
```

### HttpContext use in background threads

```csharp
// ❌ Capture scoped service in background task: disposed when request ends
_ = Task.Run(async () =>
{
    await context.SaveChangesAsync(); // ObjectDisposedException!
});

// ✅ Create a new scope
_ = Task.Run(async () =>
{
    await using var scope = serviceScopeFactory.CreateAsyncScope();
    var db = scope.ServiceProvider.GetRequiredService<AppDbContext>();
    await db.SaveChangesAsync();
});
```

### Synchronous Request.Form access

```csharp
// ❌ Read Form synchronously: sync over async
var form = HttpContext.Request.Form;

// ✅ Read asynchronously
var form = await HttpContext.Request.ReadFormAsync();
```

### Exceptions for control flow

```csharp
// ❌ Use exception to test existence: high overhead, much slower than direct checks
try
{
    var user = await _db.Users.FirstAsync(u => u.Id == id);
}
catch (InvalidOperationException)
{
    return NotFound();
}

// ✅ Use checks instead of exceptions
var user = await _db.Users.FirstOrDefaultAsync(u => u.Id == id);
if (user is null) return NotFound();
```

### Set response headers after body

```csharp
// ❌ Set header after body sent: throws exception
await next(context);
context.Response.Headers["X-Custom"] = "value"; // May throw!

// ✅ Use OnStarting callback
context.Response.OnStarting(() =>
{
    context.Response.Headers["X-Custom"] = "value";
    return Task.CompletedTask;
});
await next(context);
```

---

## Dependency injection

### Scoped service injected into Singleton

```csharp
// ❌ Scoped service injected into Singleton: lifetime mismatch
services.AddSingleton<BackgroundWorker>();
services.AddScoped<IUserRepository, UserRepository>();

// BackgroundWorker is Singleton; UserRepository is Scoped
// → UserRepository shared across requests or already disposed

// ✅ Create scope within Singleton through IServiceProvider
public class BackgroundWorker : BackgroundService
{
    private readonly IServiceScopeFactory _scopeFactory;

    public BackgroundWorker(IServiceScopeFactory scopeFactory)
        => _scopeFactory = scopeFactory;

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        await using var scope = _scopeFactory.CreateAsyncScope();
        var repo = scope.ServiceProvider.GetRequiredService<IUserRepository>();
    }
}
```

---

## LINQ best practices

### LINQ after ToList

```csharp
// ❌ ToList first, then filter: entire table loaded into memory
var results = context.Posts
    .Where(p => p.Title.StartsWith("A"))
    .ToList()
    .Where(p => SomeClientFilter(p)); // Client filtering; all rows already loaded

// ✅ Let database perform filtering as much as possible
var results = await context.Posts
    .Where(p => p.Title.StartsWith("A") && SomeDbFilter(p))
    .AsAsyncEnumerable()
    .Where(p => SomeClientFilter(p)) // Filter only rows returned by database
    .ToListAsync();
```

### Count() vs Any()

```csharp
// ❌ Count() executes complete query
if (context.Users.Count() > 0) { /* ... */ }

// ✅ Any() is more efficient: returns upon finding first row
if (await context.Users.AnyAsync()) { /* ... */ }
```

### Multiple enumeration of IEnumerable

```csharp
// ❌ IEnumerable enumerated twice
public void Process(IEnumerable<int> numbers)
{
    if (numbers.Any()) // First enumeration
    {
        foreach (var n in numbers) // Second enumeration (may re-query)
        {
            Console.WriteLine(n);
        }
    }
}

// ✅ Materialize first if multiple uses needed
public void Process(IEnumerable<int> numbers)
{
    var list = numbers.ToList(); // Enumerate only once
    if (list.Any())
    {
        foreach (var n in list)
        {
            Console.WriteLine(n);
        }
    }
}
```

### Side effects in Select

```csharp
// ❌ Side effects in Select: unpredictable execution timing
var results = users.Select(u =>
{
    _logger.LogInformation($"Processing {u.Name}"); // Side effect!
    return u.Email;
}).ToList();

// ✅ Put side effects in foreach
foreach (var user in users)
{
    _logger.LogInformation("Processing {Name}", user.Name);
}
var results = users.Select(u => u.Email).ToList();
```

---

## Review Checklist

### C# 12 new features

- [ ] Primary constructor parameters not reassigned
- [ ] Collection expression syntax consistent (no mixing old and new styles)

### Asynchronous programming

- [ ] No `Task.Wait()`, `.Result`, `async void`
- [ ] Library code uses `ConfigureAwait(false)`
- [ ] `CancellationToken` propagated throughout
- [ ] Async resources use `IAsyncDisposable` / `await using`
- [ ] No mixed synchronous and asynchronous data access

### EF Core

- [ ] No N+1 queries (navigation properties accessed in loops)
- [ ] Projection `Select()` prevents over-fetching
- [ ] Pagination: `Take()`/`Skip()` before `ToListAsync()`
- [ ] Multiple `Include()` calls use `AsSplitQuery()`
- [ ] Read-only queries use `AsNoTracking()`
- [ ] No functions on columns preventing index usage
- [ ] All database calls asynchronous

### ASP.NET Core

- [ ] HttpClient obtained through `IHttpClientFactory`
- [ ] Background tasks do not directly use scoped services
- [ ] Use `ReadFormAsync` instead of `Request.Form`
- [ ] Exceptions not used for control flow
- [ ] Response headers set through `OnStarting`

### Dependency injection

- [ ] Scoped services not injected into Singleton
- [ ] Background tasks create new scope

### LINQ

- [ ] No unnecessary LINQ after `ToList()`
- [ ] `Any()` instead of `Count() > 0`
- [ ] IEnumerable not enumerated multiple times (or materialize first)
- [ ] No side effects in Select
