# Universal Code Quality Anti-Patterns

> Language-independent code quality anti-pattern guide covering code reuse, abstraction leaks, parameter bloat, nested conditions, stringly typed code, TOCTOU, no-op updates, and other core topics. Applies to PR review in all languages.

## Contents

- [Code reuse review](#code-reuse-review)
- [Parameter bloat](#parameter-bloat)
- [Abstraction leaks](#abstraction-leaks)
- [Stringly typed code](#stringly-typed-code)
- [Nested conditional expressions](#nested-conditional-expressions)
- [Copy-paste variants](#copy-paste-variants)
- [No-op updates](#no-op-updates)
- [TOCTOU race conditions](#toctou-race-conditions)
- [Overly broad operations](#overly-broad-operations)
- [Redundant state](#redundant-state)
- [Universal quality review checklist](#universal-quality-review-checklist)

---

## Code reuse review

Before accepting new code, search the existing codebase for reusable utilities.

### Search for existing utility functions

```python
# ❌ Newly written path concatenation logic: project already has PathBuilder
def get_config_path(name):
    base = os.environ.get("APP_ROOT", ".")
    return os.path.join(base, "config", name + ".json")

# ✅ Use existing PathBuilder
def get_config_path(name):
    return PathBuilder.config(f"{name}.json")
```

```javascript
// ❌ Handwritten debounce: project already has lodash or utils/debounce.ts
function debounce(fn, ms) {
  let timer;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), ms);
  };
}

// ✅ Use existing utility function
import { debounce } from "@/utils/debounce";
```

**Review points:**
- Do new functions duplicate the names or functionality of existing utilities?
- Can inline logic be replaced with a call to an existing module?
- Check neighboring files and shared/utils directories

---

## Parameter bloat

### Function parameter count keeps growing

```python
# ❌ Add a parameter for every new requirement
def create_user(name, email, role, team, active, avatar_url, timezone):
    ...

# ✅ Use a configuration object / dataclass
@dataclass
class CreateUserParams:
    name: str
    email: str
    role: Role = Role.MEMBER
    team: str | None = None
    active: bool = True
    avatar_url: str | None = None
    timezone: str = "UTC"

def create_user(params: CreateUserParams) -> User:
    ...
```

```typescript
// ❌ 6+ positional parameters
function renderWidget(
  title: string, width: number, height: number,
  theme: string, collapsible: boolean, icon: string
) { ... }

// ✅ Options object pattern
interface WidgetOptions {
  title: string;
  width?: number;
  height?: number;
  theme?: "light" | "dark";
  collapsible?: boolean;
  icon?: string;
}
function renderWidget(options: WidgetOptions) { ... }
```

**Review points:**
- Does the function have ≥ 4 parameters? Consider an options object / dataclass
- Are new parameters merely boolean flags? Consider enum or strategy pattern
- Are there mutually exclusive parameters such as `enable_x`, `disable_y`?

---

## Abstraction leaks

### Exposing internal implementation details

```python
# ❌ Return internal ORM object: callers must understand SQLAlchemy
def get_users():
    return session.query(User).filter(User.active == True).all()

# ✅ Return domain object and hide persistence layer
def get_active_users() -> list[UserDTO]:
    rows = user_repo.find_active()
    return [UserDTO.from_row(r) for r in rows]
```

```typescript
// ❌ Component receives raw API response structure
<UserCard user={apiResponse.data.results[0]} />

// ✅ Component receives domain type; adapter handles mapping
interface UserSummary {
  displayName: string;
  avatarUrl: string;
}
<UserCard user={adaptUser(apiResponse)} />
```

**Review points:**
- Does the function's return type leak underlying implementation (ORM, HTTP client, file format)?
- Does the component/function depend on external system data structures?
- Are existing abstraction boundaries violated?

---

## Stringly typed code

### Raw strings instead of constants/enums

```python
# ❌ Magic strings scattered throughout
if status == "active":
    ...
if role == "admin":
    ...

# ✅ Use enum
class Status(StrEnum):
    ACTIVE = "active"
    SUSPENDED = "suspended"
    ARCHIVED = "archived"

if user.status == Status.ACTIVE:
    ...
```

```typescript
// ❌ Raw string event names: typos produce no error
emitter.emit("userCreated", data);
emitter.on("usercreated", handler); // bug: typo

// ✅ Constants or branded type
const Events = {
  USER_CREATED: "userCreated",
  USER_SUSPENDED: "userSuspended",
} as const;
emitter.emit(Events.USER_CREATED, data);
```

**Review points:**
- Are strings used instead of existing enum/union types?
- Are event names, action types, status values scattered across files?
- Are string comparisons case-sensitive but unvalidated?

---

## Nested conditional expressions

### Ternary chains and nested if/else

```python
# ❌ Ternary chain is difficult to read
label = (
    "Admin" if role == "admin" else
    "Manager" if role == "manager" else
    "Viewer" if role == "viewer" else
    "Unknown"
)

# ✅ Lookup table or match
ROLE_LABELS = {
    "admin": "Admin",
    "manager": "Manager",
    "viewer": "Viewer",
}
label = ROLE_LABELS.get(role, "Unknown")
```

```typescript
// ❌ Nested ternary
const bg = isHovered
  ? isSelected ? "blue" : "gray"
  : isSelected ? "navy" : "white";

// ✅ Lookup table (lookup map)
const bgMap: Record<string, string> = {
  "true-true": "blue",
  "true-false": "gray",
  "false-true": "navy",
  "false-false": "white",
};
const bg = bgMap[`${isHovered}-${isSelected}`];
```

```python
# ❌ Nested if 3+ levels
def process(order):
    if order is not None:
        if order.items:
            for item in order.items:
                if item.price > 0:
                    ...

# ✅ Early return + guard clauses
def process(order):
    if not order or not order.items:
        return
    for item in order.items:
        if item.price <= 0:
            continue
        ...
```

**Review points:**
- Are ternary expressions nested ≥ 2 levels?
- Are if/else statements nested ≥ 3 levels?
- Can a lookup table, early return, or match replace them?

---

## Copy-paste variants

### Near-duplicate code blocks

```python
# ❌ Two functions almost identical, differing only by field names
def format_user(user):
    return f"{user.first_name} {user.last_name} ({user.email})"

def format_employee(emp):
    return f"{emp.first_name} {emp.last_name} ({emp.work_email})"

# ✅ Unified abstraction
def format_person(first: str, last: str, email: str) -> str:
    return f"{first} {last} ({email})"
```

```typescript
// ❌ Copy-paste handler with only URL changed
async function deletePost(id: string) {
  await fetch(`/api/posts/${id}`, { method: "DELETE" });
  router.push("/posts");
}
async function deleteComment(id: string) {
  await fetch(`/api/comments/${id}`, { method: "DELETE" });
  router.push("/comments");
}

// ✅ Parameterize
async function deleteResource(resource: string, id: string) {
  await fetch(`/api/${resource}/${id}`, { method: "DELETE" });
  router.push(`/${resource}`);
}
```

**Review points:**
- Are there ≥ 2 blocks differing only by variable names/URLs/strings?
- Can a parameterized shared function be extracted?
- Can template method or strategy eliminate variants?

---

## No-op updates

### Unconditionally triggering state updates

```typescript
// ❌ Each poll triggers update, even when data is unchanged
useEffect(() => {
  const interval = setInterval(() => {
    fetch("/api/status").then(r => r.json()).then(setStatus);
  }, 5000);
  return () => clearInterval(interval);
}, []);

// ✅ Update only when value changes
useEffect(() => {
  const interval = setInterval(() => {
    fetch("/api/status")
      .then(r => r.json())
      .then(data => {
        setStatus(prev => isEqual(prev, data) ? prev : data);
      });
  }, 5000);
  return () => clearInterval(interval);
}, []);
```

```python
# ❌ Each loop writes to DB, even when value is unchanged
for item in items:
    item.status = compute_status(item)
    session.commit()

# ✅ Write only on change
for item in items:
    new_status = compute_status(item)
    if item.status != new_status:
        item.status = new_status
        session.commit()
```

**Review points:**
- Do polling / interval / event handlers update unconditionally?
- Does a wrapper function respect same-reference return?
- Do DB writes check for actual changes?

---

## TOCTOU race conditions

### Time-of-Check-to-Time-of-Use

```python
# ❌ Check before acting: file may be deleted/created in between
if os.path.exists(path):
    with open(path) as f:
        data = f.read()

# ✅ Act directly + handle exceptions
try:
    with open(path) as f:
        data = f.read()
except FileNotFoundError:
    data = None
```

```python
# ❌ Check balance → debit is a non-atomic two-step operation
if account.balance >= amount:
    account.balance -= amount

# ✅ Atomic operation or lock
with account.lock:
    if account.balance < amount:
        raise InsufficientFundsError()
    account.balance -= amount
```

```typescript
// ❌ Check-then-act is unsafe in async environments
if (!fileExists(path)) {
  await writeFile(path, content);
}

// ✅ Act directly + catch
try {
  await writeFile(path, content, { flag: "wx" });
} catch (e) {
  if (e.code === "EEXIST") { /* handle */ }
  else throw e;
}
```

**Review points:**
- Can `if exists → operate` be replaced with `try operate → catch`?
- Are multi-step state changes within a transaction/lock?
- Is there an await between check and act in async operations?

---

## Overly broad operations

### Reading excessive data

```python
# ❌ Read whole file then take first line
content = Path("log.txt").read_text()
first_line = content.split("\n")[0]

# ✅ Read only first line, without loading entire file
with open("log.txt") as f:
    first_line = f.readline()
```

```typescript
// ❌ Load all items then filter
const allItems = await db.query("SELECT * FROM orders");
const pending = allItems.filter(o => o.status === "pending");

// ✅ Filter at database layer
const pending = await db.query(
  "SELECT * FROM orders WHERE status = ?", ["pending"]
);
```

```python
# ❌ Read whole list to find one record
users = list(User.objects.all())
user = next(u for u in users if u.id == user_id)

# ✅ Precise query
user = User.objects.get(id=user_id)
```

**Review points:**
- Is an entire collection/file read to use only a small portion?
- Can filtering be pushed to database/storage layer?
- Do API calls support pagination/limit parameters?

---

## Redundant state

### State can be derived

```typescript
// ❌ Store both fullName and firstName + lastName
interface User {
  firstName: string;
  lastName: string;
  fullName: string;  // redundant
}

// ✅ fullName is derived
interface User {
  firstName: string;
  lastName: string;
}
const fullName = `${user.firstName} ${user.lastName}`;
```

```python
# ❌ Cached value can become stale when source data changes
class Order:
    total: float
    item_count: int       # redundant if len(items) gives the same
    items: list[Item]

# ✅ Derive or use property
class Order:
    items: list[Item]

    @property
    def total(self) -> float:
        return sum(item.price for item in self.items)

    @property
    def item_count(self) -> int:
        return len(self.items)
```

**Review points:**
- Can fields be derived from other fields?
- Do cached values have an invalidation mechanism?
- Can observer/effect be replaced with direct calls?

---

## Universal quality review checklist

- [ ] **Reuse review**: searched existing utilities/helpers; no reinvented wheels?
- [ ] **Parameter count**: function has ≤ 3 parameters? Use options object / dataclass if more?
- [ ] **Abstraction boundaries**: return types do not expose internals (ORM, HTTP client, file format)?
- [ ] **Type safety**: no magic strings instead of existing enum/constant/union type?
- [ ] **Conditional depth**: ternary nesting ≤ 1 level? if/else nesting ≤ 2 levels?
- [ ] **DRY**: no copy-paste-with-variation (≥ 2 similar code blocks)?
- [ ] **No-op guards**: polling / interval / event handler has change-detection guard?
- [ ] **TOCTOU**: `if exists → operate` replaced by `try operate → catch`?
- [ ] **Data precision**: no reading whole collection/file merely to obtain a subset?
- [ ] **Redundant state**: no stored fields derivable from others?
