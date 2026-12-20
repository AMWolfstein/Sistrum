# Performance Review Guide

Performance review guide covering frontend, backend, database, algorithmic complexity, and API performance.

## Contents

- [Frontend performance (Core Web Vitals)](#frontend-performance-core-web-vitals)
- [JavaScript performance](#javascript-performance)
- [Memory management](#memory-management)
- [Database performance](#database-performance)
- [API performance](#api-performance)
- [Algorithmic complexity](#algorithmic-complexity)
- [Performance review checklist](#performance-review-checklist)

---

## Frontend performance (Core Web Vitals)

### 2024 core metrics

| Metric | Full name | Target | Meaning |
|------|------|--------|------|
| **LCP** | Largest Contentful Paint | ≤ 2.5s | Time to paint the largest content |
| **INP** | Interaction to Next Paint | ≤ 200ms | Interaction response time (replaced FID in 2024) |
| **CLS** | Cumulative Layout Shift | ≤ 0.1 | Cumulative layout shift |
| **FCP** | First Contentful Paint | ≤ 1.8s | First content paint |
| **TBT** | Total Blocking Time | ≤ 200ms | Main thread blocking time |

### LCP optimization checks

```javascript
// ❌ Lazy-load LCP image — delays critical content
<img src="hero.jpg" loading="lazy" />

// ✅ Load the LCP image immediately
<img src="hero.jpg" fetchpriority="high" />

// ❌ Unoptimized image format
<img src="hero.png" />  // PNG file is too large

// ✅ Modern image formats and responsive images
<picture>
  <source srcset="hero.avif" type="image/avif" />
  <source srcset="hero.webp" type="image/webp" />
  <img src="hero.jpg" alt="Hero" />
</picture>
```

**Review points:**
- [ ] Does the LCP element use `fetchpriority="high"`?
- [ ] Are WebP/AVIF formats used?
- [ ] Is server-side rendering or static generation used?
- [ ] Is the CDN configured correctly?

### FCP optimization checks

```html
<!-- ❌ Render-blocking CSS -->
<link rel="stylesheet" href="all-styles.css" />

<!-- ✅ Inline critical CSS and load the rest asynchronously -->
<style>/* Critical above-the-fold styles */</style>
<link rel="preload" href="styles.css" as="style" onload="this.onload=null;this.rel='stylesheet'" />

<!-- ❌ Render-blocking fonts -->
@font-face {
  font-family: 'CustomFont';
  src: url('font.woff2');
}

<!-- ✅ Optimize font display -->
@font-face {
  font-family: 'CustomFont';
  src: url('font.woff2');
  font-display: swap;  /* Use system fonts initially and swap after loading */
}
```

### INP optimization checks

```javascript
// ❌ Long task blocks the main thread
button.addEventListener('click', () => {
  // Synchronous operation taking 500ms
  processLargeData(data);
  updateUI();
});

// ✅ Split long tasks
button.addEventListener('click', async () => {
  // Yield to the main thread
  await scheduler.yield?.() ?? new Promise(r => setTimeout(r, 0));

  // Process in batches
  for (const chunk of chunks) {
    processChunk(chunk);
    await scheduler.yield?.();
  }
  updateUI();
});

// ✅ Use a Web Worker for complex computation
const worker = new Worker('heavy-computation.js');
worker.postMessage(data);
worker.onmessage = (e) => updateUI(e.data);
```

### CLS optimization checks

```css
/* ❌ Media without specified dimensions */
img { width: 100%; }

/* ✅ Reserve space */
img {
  width: 100%;
  aspect-ratio: 16 / 9;
}

/* ❌ Dynamically inserted content causes layout shifts */
.ad-container { }

/* ✅ Reserve a fixed height */
.ad-container {
  min-height: 250px;
}
```

**CLS review checklist:**
- [ ] Do images/videos have width/height or aspect-ratio?
- [ ] Does font loading use `font-display: swap`?
- [ ] Is space reserved for dynamic content?
- [ ] Is inserting content above existing content avoided?

---

## JavaScript performance

### Code splitting and lazy loading

```javascript
// ❌ Load all code at once
import { HeavyChart } from './charts';
import { PDFExporter } from './pdf';
import { AdminPanel } from './admin';

// ✅ Load on demand
const HeavyChart = lazy(() => import('./charts'));
const PDFExporter = lazy(() => import('./pdf'));

// ✅ Route-level code splitting
const routes = [
  {
    path: '/dashboard',
    component: lazy(() => import('./pages/Dashboard')),
  },
  {
    path: '/admin',
    component: lazy(() => import('./pages/Admin')),
  },
];
```

### Bundle size optimization

```javascript
// ❌ Import entire library
import _ from 'lodash';
import moment from 'moment';

// ✅ Import on demand
import debounce from 'lodash/debounce';
import { format } from 'date-fns';

// ❌ No tree shaking
export default {
  fn1() {},
  fn2() {},  // Unused but bundled
};

// ✅ Named exports support tree shaking
export function fn1() {}
export function fn2() {}
```

**Bundle review checklist:**
- [ ] Is dynamic import() used for code splitting?
- [ ] Are large libraries imported on demand?
- [ ] Has bundle size been analyzed (webpack-bundle-analyzer)?
- [ ] Are there unused dependencies?

### List rendering optimization

```javascript
// ❌ Render a large list
function List({ items }) {
  return (
    <ul>
      {items.map(item => <li key={item.id}>{item.name}</li>)}
    </ul>
  );  // 10,000 records = 10,000 DOM nodes
}

// ✅ Virtual list — render visible items only
import { FixedSizeList } from 'react-window';

function VirtualList({ items }) {
  return (
    <FixedSizeList
      height={400}
      itemCount={items.length}
      itemSize={35}
    >
      {({ index, style }) => (
        <div style={style}>{items[index].name}</div>
      )}
    </FixedSizeList>
  );
}
```

**Large-data review points:**
- [ ] Do lists exceeding 100 items use virtual scrolling?
- [ ] Do tables support pagination or virtualization?
- [ ] Is there unnecessary full rendering?

---

## Memory management

### Common memory leaks

#### 1. Unremoved event listeners

```javascript
// ❌ Event remains registered after component unmounts
useEffect(() => {
  window.addEventListener('resize', handleResize);
}, []);

// ✅ Remove event listener
useEffect(() => {
  window.addEventListener('resize', handleResize);
  return () => window.removeEventListener('resize', handleResize);
}, []);
```

#### 2. Uncleared timers

```javascript
// ❌ Timer not cleared
useEffect(() => {
  setInterval(fetchData, 5000);
}, []);

// ✅ Clear timer
useEffect(() => {
  const timer = setInterval(fetchData, 5000);
  return () => clearInterval(timer);
}, []);
```

#### 3. Closure references

```javascript
// ❌ Closure retains a large object reference
function createHandler() {
  const largeData = new Array(1000000).fill('x');

  return function handler() {
    // largeData is retained by the closure and cannot be collected
    console.log(largeData.length);
  };
}

// ✅ Keep only necessary data
function createHandler() {
  const largeData = new Array(1000000).fill('x');
  const length = largeData.length;  // Keep only the value needed

  return function handler() {
    console.log(length);
  };
}
```

#### 4. Unclosed subscriptions

```javascript
// ❌ WebSocket/EventSource not closed
useEffect(() => {
  const ws = new WebSocket('wss://...');
  ws.onmessage = handleMessage;
}, []);

// ✅ Close connection
useEffect(() => {
  const ws = new WebSocket('wss://...');
  ws.onmessage = handleMessage;
  return () => ws.close();
}, []);
```

### Memory review checklist

```markdown
- [ ] Do useEffect calls have cleanup functions?
- [ ] Are event listeners removed on component unmount?
- [ ] Are timers cleared?
- [ ] Are WebSocket/SSE connections closed?
- [ ] Are large objects released promptly?
- [ ] Do global variables accumulate data?
```

### Detection tools

| Tool | Purpose |
|------|------|
| Chrome DevTools Memory | Heap snapshot analysis |
| MemLab (Meta) | Automated memory leak detection |
| Performance Monitor | Real-time memory monitoring |

---

## Database performance

### N+1 query problem

```python
# ❌ N+1 problem — 1 + N queries
users = User.objects.all()  # 1 query
for user in users:
    print(user.profile.bio)  # N queries (one per user)

# ✅ Eager loading — 2 queries
users = User.objects.select_related('profile').all()
for user in users:
    print(user.profile.bio)  # No additional queries

# ✅ Use prefetch_related for many-to-many relationships
posts = Post.objects.prefetch_related('tags').all()
```

```javascript
// TypeORM example
// ❌ N+1 problem
const users = await userRepository.find();
for (const user of users) {
  const posts = await user.posts;  // Query on every iteration
}

// ✅ Eager Loading
const users = await userRepository.find({
  relations: ['posts'],
});
```

### Index optimization

```sql
-- ❌ Full table scan
SELECT * FROM orders WHERE status = 'pending';

-- ✅ Add an index
CREATE INDEX idx_orders_status ON orders(status);

-- ❌ Index cannot be used: function operation
SELECT * FROM users WHERE YEAR(created_at) = 2024;

-- ✅ Range query can use an index
SELECT * FROM users
WHERE created_at >= '2024-01-01' AND created_at < '2025-01-01';

-- ❌ Index cannot be used: LIKE leading wildcard
SELECT * FROM products WHERE name LIKE '%phone%';

-- ✅ Prefix matching can use an index
SELECT * FROM products WHERE name LIKE 'phone%';
```

### Query optimization

```sql
-- ❌ SELECT * retrieves unnecessary columns
SELECT * FROM users WHERE id = 1;

-- ✅ Query only required columns
SELECT id, name, email FROM users WHERE id = 1;

-- ❌ Large table without LIMIT
SELECT * FROM logs WHERE type = 'error';

-- ✅ Paginated query
SELECT * FROM logs WHERE type = 'error' LIMIT 100 OFFSET 0;

-- ❌ Execute queries inside a loop
for id in user_ids:
    cursor.execute("SELECT * FROM users WHERE id = %s", (id,))

-- ✅ Batch query
cursor.execute("SELECT * FROM users WHERE id IN %s", (tuple(user_ids),))
```

### Database review checklist

```markdown
🔴 Mandatory checks:
- [ ] Are there N+1 queries?
- [ ] Are WHERE clause columns indexed?
- [ ] Is SELECT * avoided?
- [ ] Do large-table queries have LIMIT?

🟡 Recommended checks:
- [ ] Is EXPLAIN used to analyze query plans?
- [ ] Is composite index column order correct?
- [ ] Are there unused indexes?
- [ ] Is slow query logging monitored?
```

---

## API performance

### Pagination implementation

```javascript
// ❌ Return all data
app.get('/users', async (req, res) => {
  const users = await User.findAll();  // May return 100,000 records
  res.json(users);
});

// ✅ Pagination with maximum limit
app.get('/users', async (req, res) => {
  const page = parseInt(req.query.page) || 1;
  const limit = Math.min(parseInt(req.query.limit) || 20, 100);  // Maximum 100
  const offset = (page - 1) * limit;

  const { rows, count } = await User.findAndCountAll({
    limit,
    offset,
    order: [['id', 'ASC']],
  });

  res.json({
    data: rows,
    pagination: {
      page,
      limit,
      total: count,
      totalPages: Math.ceil(count / limit),
    },
  });
});
```

### Caching strategy

```javascript
// ✅ Redis caching example
async function getUser(id) {
  const cacheKey = `user:${id}`;

  // 1. Check cache
  const cached = await redis.get(cacheKey);
  if (cached) {
    return JSON.parse(cached);
  }

  // 2. Query database
  const user = await db.users.findById(id);

  // 3. Write cache (set expiration)
  await redis.setex(cacheKey, 3600, JSON.stringify(user));

  return user;
}

// ✅ HTTP caching headers
app.get('/static-data', (req, res) => {
  res.set({
    'Cache-Control': 'public, max-age=86400',  // 24 hours
    'ETag': 'abc123',
  });
  res.json(data);
});
```

### Response compression

```javascript
// ✅ Enable Gzip/Brotli compression
const compression = require('compression');
app.use(compression());

// ✅ Return only necessary fields
// Request: GET /users?fields=id,name,email
app.get('/users', async (req, res) => {
  const fields = req.query.fields?.split(',') || ['id', 'name'];
  const users = await User.findAll({
    attributes: fields,
  });
  res.json(users);
});
```

### Rate-limit protection

```javascript
// ✅ Rate limiting
const rateLimit = require('express-rate-limit');

const limiter = rateLimit({
  windowMs: 60 * 1000,  // 1 minute
  max: 100,             // At most 100 requests
  message: { error: 'Too many requests, please try again later.' },
});

app.use('/api/', limiter);
```

### API review checklist

```markdown
- [ ] Are list endpoints paginated?
- [ ] Is the maximum page size limited?
- [ ] Is frequently accessed data cached?
- [ ] Is response compression enabled?
- [ ] Is rate limiting present?
- [ ] Are only necessary fields returned?
```

---

## Algorithmic complexity

### Common complexity comparison

| Complexity | Name | 10 items | 1,000 items | 1 million items | Example |
|--------|------|-------|---------|----------|------|
| O(1) | Constant | 1 | 1 | 1 | Hash lookup |
| O(log n) | Logarithmic | 3 | 10 | 20 | Binary search |
| O(n) | Linear | 10 | 1000 | 1 million | Array traversal |
| O(n log n) | Linearithmic | 33 | 10000 | 20 million | Quicksort |
| O(n²) | Quadratic | 100 | 1 million | 1 trillion | Nested loops |
| O(2ⁿ) | Exponential | 1024 | ∞ | ∞ | Recursive Fibonacci |

### Identification in code review

```javascript
// ❌ O(n²) — nested loops
function findDuplicates(arr) {
  const duplicates = [];
  for (let i = 0; i < arr.length; i++) {
    for (let j = i + 1; j < arr.length; j++) {
      if (arr[i] === arr[j]) {
        duplicates.push(arr[i]);
      }
    }
  }
  return duplicates;
}

// ✅ O(n) — use Set
function findDuplicates(arr) {
  const seen = new Set();
  const duplicates = new Set();
  for (const item of arr) {
    if (seen.has(item)) {
      duplicates.add(item);
    }
    seen.add(item);
  }
  return [...duplicates];
}
```

```javascript
// ❌ O(n²) — call includes on every iteration
function removeDuplicates(arr) {
  const result = [];
  for (const item of arr) {
    if (!result.includes(item)) {  // includes is O(n)
      result.push(item);
    }
  }
  return result;
}

// ✅ O(n) — use Set
function removeDuplicates(arr) {
  return [...new Set(arr)];
}
```

```javascript
// ❌ O(n) lookup — traverse every time
const users = [{ id: 1, name: 'A' }, { id: 2, name: 'B' }, ...];

function getUser(id) {
  return users.find(u => u.id === id);  // O(n)
}

// ✅ O(1) lookup — use Map
const userMap = new Map(users.map(u => [u.id, u]));

function getUser(id) {
  return userMap.get(id);  // O(1)
}
```

### Space complexity considerations

```javascript
// ⚠️ O(n) space — create a new array
const doubled = arr.map(x => x * 2);

// ✅ O(1) space — modify in place (if allowed)
for (let i = 0; i < arr.length; i++) {
  arr[i] *= 2;
}

// ⚠️ Excessive recursion depth may cause stack overflow
function factorial(n) {
  if (n <= 1) return 1;
  return n * factorial(n - 1);  // O(n) stack space
}

// ✅ Iterative version uses O(1) space
function factorial(n) {
  let result = 1;
  for (let i = 2; i <= n; i++) {
    result *= i;
  }
  return result;
}
```

### Complexity review questions

```markdown
💡 "This nested loop has O(n²) complexity and will have performance issues with large datasets."
🔴 "Array.includes() is used inside a loop, making the overall complexity O(n²); consider Set."
🟡 "This recursion depth may cause stack overflow; consider iteration or tail recursion."
```

---

## Performance review checklist

### 🔴 Mandatory checks (blocking level)

**Frontend:**
- [ ] Is the LCP image lazy-loaded? (It should not be.)
- [ ] Is `transition: all` present?
- [ ] Are width/height/top/left animated?
- [ ] Are lists exceeding 100 items virtualized?

**Backend:**
- [ ] Are there N+1 queries?
- [ ] Are list endpoints paginated?
- [ ] Is SELECT * used to query large tables?

**General:**
- [ ] Are there nested loops with O(n²) or worse complexity?
- [ ] Do useEffect and event listeners have cleanup?

### 🟡 Recommended checks (important level)

**Frontend:**
- [ ] Is code splitting used?
- [ ] Are large libraries imported on demand?
- [ ] Do images use WebP/AVIF?
- [ ] Are there unused dependencies?

**Backend:**
- [ ] Is frequently accessed data cached?
- [ ] Are WHERE columns indexed?
- [ ] Is slow query monitoring present?

**API：**
- [ ] Is response compression enabled?
- [ ] Is rate limiting present?
- [ ] Are only necessary fields returned?

### 🟢 Optimization suggestions (advisory level)

- [ ] Has bundle size been analyzed?
- [ ] Is a CDN used?
- [ ] Is performance monitoring present?
- [ ] Have benchmarks been run?

---

## Performance metric thresholds

### Frontend metrics

| Metric | Good | Needs improvement | Poor |
|------|-----|--------|-----|
| LCP | ≤ 2.5s | 2.5-4s | > 4s |
| INP | ≤ 200ms | 200-500ms | > 500ms |
| CLS | ≤ 0.1 | 0.1-0.25 | > 0.25 |
| FCP | ≤ 1.8s | 1.8-3s | > 3s |
| Bundle Size (JS) | < 200KB | 200-500KB | > 500KB |

### Backend metrics

| Metric | Good | Needs improvement | Poor |
|------|-----|--------|-----|
| API response time | < 100ms | 100-500ms | > 500ms |
| Database query | < 50ms | 50-200ms | > 200ms |
| Page load | < 3s | 3-5s | > 5s |

---

## Recommended tools

### Frontend performance

| Tool | Purpose |
|------|------|
| [Lighthouse](https://developer.chrome.com/docs/lighthouse/) | Core Web Vitals testing |
| [WebPageTest](https://www.webpagetest.org/) | Detailed performance analysis |
| [webpack-bundle-analyzer](https://github.com/webpack-contrib/webpack-bundle-analyzer) | Bundle analysis |
| [Chrome DevTools Performance](https://developer.chrome.com/docs/devtools/performance/) | Runtime performance analysis |

### Memory detection

| Tool | Purpose |
|------|------|
| [MemLab](https://github.com/facebookincubator/memlab) | Automated memory leak detection |
| Chrome Memory Tab | Heap snapshot analysis |

### Backend performance

| Tool | Purpose |
|------|------|
| EXPLAIN | Database query plan analysis |
| [pganalyze](https://pganalyze.com/) | PostgreSQL performance monitoring |
| [New Relic](https://newrelic.com/) / [Datadog](https://www.datadoghq.com/) | APM monitoring |

---

## Low-level efficiency anti-patterns

Code-level efficiency mistakes independent of architectural performance issues. Supplements resource management and concurrency defects already covered in [common-bugs-checklist.md](common-bugs-checklist.md).

### Unnecessary repeated work

- [ ] Is the same function/query called repeatedly within a single request/render?
- [ ] Are files/configuration repeatedly read inside loops (loop-invariant)?
- [ ] Can computation results be cached or passed downstream?

```typescript
// ❌ Repeat loop-invariant work inside a loop
for (const path of paths) {
  const config = JSON.parse(fs.readFileSync("config.json", "utf-8"));
  processFile(path, config);
}

// ✅ Move it outside the loop
const config = JSON.parse(fs.readFileSync("config.json", "utf-8"));
for (const path of paths) processFile(path, config);
```

### Missed concurrency opportunities

- [ ] Are independent async operations awaited sequentially?
- [ ] Can `Promise.all` / `asyncio.gather` / `tokio::join!` run them concurrently?

```typescript
// ❌ Sequential await
const a = await fetchA();
const b = await fetchB();

// ✅ Concurrent execution
const [a, b] = await Promise.all([fetchA(), fetchB()]);
```

### Hot path bloat

- [ ] Does module-level/import-time code perform heavy operations (file I/O, networking, large object construction)?
- [ ] Are there initializations on per-request paths that can be deferred?
- [ ] Does startup code block the first request?

### Unbounded data structures

> For resource lifecycle defects (unclosed connections, unremoved listeners, uncleared timers), see [common-bugs-checklist.md → Resource Management](common-bugs-checklist.md#resource-management). This section focuses on *capacity limits*.

- [ ] Do global dictionaries/lists/caches have a `max-size` or TTL?
- [ ] Do accumulating data structures (queues, logs, metrics buffers) have upper limits?
- [ ] Are per-request objects persistently referenced, preventing garbage collection?

```python
# ❌ Unbounded cache
_cache: dict[str, Any] = {}

# ✅ Bounded LRU
from functools import lru_cache

@lru_cache(maxsize=256)
def get_cached(key: str) -> Any:
    return expensive_computation(key)
```

---

## Reference resources

- [Core Web Vitals - web.dev](https://web.dev/articles/vitals)
- [Optimizing Core Web Vitals - Vercel](https://vercel.com/guides/optimizing-core-web-vitals-in-2024)
- [MemLab - Meta Engineering](https://engineering.fb.com/2022/09/12/open-source/memlab/)
- [Big O Cheat Sheet](https://www.bigocheatsheet.com/)
- [N+1 Query Problem - Stack Overflow](https://stackoverflow.com/questions/97197/what-is-the-n1-selects-problem-in-orm-object-relational-mapping)
- [API Performance Optimization](https://algorithmsin60days.com/blog/optimizing-api-performance/)
