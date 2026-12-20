# N+1 Query Problem — Cross-Language Guide

> N+1 queries are the most common performance anti-pattern in ORM and database access layers. This document covers the definition, detection, general solutions, and cross-language code examples.

## Contents

- [Problem definition](#problem-definition)
- [Performance impact](#performance-impact)
- [Detection methods](#detection-methods)
- [General solutions](#general-solutions)
- [Language-specific implementations](#language-specific-implementations)
- [Review Checklist](#review-checklist)

---

## Problem definition

N+1 queries occur when **one query retrieves N records, followed by N additional queries in a loop** to retrieve related data.

```
Request flow:
  1 query   → Retrieve N primary records
  N queries → Query related data once per primary record
  ─────────
  Total: 1 + N queries
```

### Harm

| Problem | Impact |
|------|------|
| **Linear query growth** | 100 records = 101 SQL statements; 1000 = 1001 |
| **Accumulated network latency** | Each query has round-trip latency (RTT); N round trips >> 1 batch query |
| **Connection pool exhaustion** | Numerous queries occupy database connections and slow the entire application |
| **Hard to detect in development** | Small development datasets hide N+1; performance collapses with large production datasets |

---

## Performance impact

### Scenario comparison: retrieving 100 users and their orders

| Approach | SQL count | Latency (assuming RTT=1ms) | Suitable scenarios |
|------|----------|---------------------|---------|
| N+1 lazy loading | 101 | ~101ms | Extremely small datasets |
| Eager loading (JOIN) | 1 | ~1ms | One-to-many, moderate dataset |
| Eager loading (IN) | 2 | ~2ms | Many-to-many, large datasets |
| DataLoader / batch | 2 | ~2ms | GraphQL / complex graph queries |

### SQL count comparison

```sql
-- ❌ N+1: 1 + 100 = 101 queries
SELECT * FROM users;                          -- 1 query
SELECT * FROM orders WHERE user_id = 1;       -- query 2
SELECT * FROM orders WHERE user_id = 2;       -- query 3
...
SELECT * FROM orders WHERE user_id = 100;     -- query 101

-- ✅ Batch: 2 queries
SELECT * FROM users;
SELECT * FROM orders WHERE user_id IN (1,2,...,100);
```

---

## Detection methods

### 1. ORM SQL logging

Enable SQL logging and observe query counts in testing or development:

```python
# Django
import logging
logging.getLogger('django.db.backends').setLevel(logging.DEBUG)

# SQLAlchemy
import logging
logging.getLogger('sqlalchemy.engine').setLevel(logging.INFO)
```

```java
// Spring Boot application.yml
spring:
  jpa:
    show-sql: true
    properties:
      hibernate.format_sql: true
```

```csharp
// EF Core
optionsBuilder.LogTo(Console.WriteLine, LogLevel.Information);
```

### 2. Query-count assertions

Assert the SQL query count in tests:

```python
# Django: django-assert-num-queries
from django.test.utils import CaptureQueriesContext
from django.db import connection

with CaptureQueriesContext(connection) as ctx:
    list(User.objects.select_related("profile").all())
assert len(ctx) <= 2  # Expect at most 2 queries
```

```java
// Hibernate: p6spy or datasource-proxy
// Count SQL executions in tests
assertThat(sqlCount).isLessThanOrEqualTo(2);
```

### 3. APM / database monitoring tools

- **Django Debug Toolbar** — Displays SQL count and timing in real time
- **p6spy** (Java) — JDBC interception, logs all SQL
- **MiniProfiler** (.NET) — Embedded SQL statistics on the page
- **DataDog / New Relic** — Production slow-query alerts

---

## General solutions

### Solution 1: Eager Loading (JOIN preloading)

Retrieve primary and related records in a single JOIN query. Suitable for one-to-one and one-to-many relationships.

### Solution 2: Batch Fetching (IN clause batch query)

Two queries: primary records + `WHERE id IN (...)` to fetch related records in batches. Suitable for many-to-many relationships and large datasets.

### Solution 3: DataLoader Pattern

In GraphQL or complex graph queries, collect all required IDs and combine them into one batch query.

```
// DataLoader pseudocode
class DataLoader<K, V> {
    load(K key) → V         // Register demand without querying immediately
    loadAll([K]) → [V]      // Combine into one batch query
}
```

### Solution 4: Projection

Query only required fields to reduce data transfer:

```sql
-- ❌ Retrieve all columns
SELECT * FROM users JOIN profiles ON ...

-- ✅ Project only the required fields
SELECT u.name, p.avatar_url FROM users u JOIN profiles p ON ...
```

---

## Language-specific implementations

### Python / Django

> See the [Django Guide](../django.md#n1-query-optimization) for details.

```python
# ForeignKey / OneToOne → select_related (SQL JOIN)
books = Book.objects.select_related("publisher")

# M2M / reverse FK → prefetch_related (2 queries + Python merge)
authors = Author.objects.prefetch_related("books")

# Nested preloading
authors = Author.objects.prefetch_related("books__publisher")

# Fine-grained control with Prefetch objects
from django.db.models import Prefetch
authors = Author.objects.prefetch_related(
    Prefetch("books", queryset=Book.objects.filter(published=True), to_attr="published_books")
)
```

### Python / SQLAlchemy (FastAPI)

> See the [FastAPI Guide](../fastapi.md#database-sessions--n1) for details.

```python
from sqlalchemy.orm import selectinload

# selectinload: batch loading with an IN clause (recommended for async scenarios)
stmt = select(Order).options(selectinload(Order.customer))

# joinedload: JOIN loading
stmt = select(Order).options(joinedload(Order.customer))
```

### Java / JPA (Spring Boot)

> See the [Java Guide](../java.md) for details.

```java
// ❌ FetchType.EAGER or lazy loading triggered in a loop
@OneToMany(fetch = FetchType.EAGER)  // Dangerous!

// ✅ JOIN FETCH
@Query("SELECT u FROM User u JOIN FETCH u.orders")
List<User> findAllWithOrders();

// ✅ @EntityGraph (declarative)
@EntityGraph(attributePaths = {"orders", "profile"})
List<User> findAll();

// ✅ @BatchSize (reduces N+1 to N/batchSize + 1)
@OneToMany
@BatchSize(size = 50)
private List<Order> orders;
```

### C# / EF Core

> See the [C# Guide](../csharp.md) for details.

```csharp
// ❌ N+1: foreach triggers lazy loading
foreach (var blog in await context.Blogs.ToListAsync())
    foreach (var post in blog.Posts)  // Queries on every iteration!

// ✅ Include + ThenInclude
var blogs = await context.Blogs
    .Include(b => b.Posts)
    .ToListAsync();

// ✅ Projection (safest, avoids over-fetching)
var data = await context.Blogs
    .Select(b => new { b.Url, PostTitles = b.Posts.Select(p => p.Title) })
    .ToListAsync();
```

### PHP / Laravel / Doctrine

> See the [PHP Guide](../php.md) for details.

```php
// ❌ Query inside a loop
foreach ($orders as $order) {
    $customer = $customerRepo->find($order->customerId);
    render($order, $customer);
}

// ✅ Batch preloading
$customerIds = array_unique(array_map(fn($o) => $o->customerId, $orders));
$customers = $customerRepo->findByIds($customerIds);

foreach ($orders as $order) {
    render($order, $customers[$order->customerId] ?? null);
}

// Laravel Eloquent: with()
$orders = Order::with('customer')->get();

// Doctrine: JOIN FETCH
$dql = 'SELECT o, c FROM Order o JOIN o.customer c';
```

### TypeScript / Prisma

```typescript
// ❌ N+1
const users = await prisma.user.findMany();
for (const user of users) {
    user.posts = await prisma.post.findMany({ where: { userId: user.id } });
}

// ✅ include (Prisma automatically generates JOIN or batch queries)
const users = await prisma.user.findMany({
    include: { posts: true },
});

// ✅ Nested include
const users = await prisma.user.findMany({
    include: {
        posts: {
            include: { comments: true },
        },
    },
});
```

---

## Review Checklist

### Detection
- [ ] SQL logging or query-count monitoring enabled
- [ ] Tests contain query-count assertions
- [ ] APM tools configured with N+1 alerts

### Fixes
- [ ] ForeignKey / OneToOne relationships use JOIN eager loading
- [ ] M2M / reverse relationships use IN batch preloading
- [ ] Avoid triggering database queries inside loops
- [ ] Use projection to retrieve only required fields

### Architecture
- [ ] Paginate list APIs to avoid loading too many records at once
- [ ] Use DataLoader for GraphQL scenarios
- [ ] Use a caching strategy (Redis) for frequently read related data
