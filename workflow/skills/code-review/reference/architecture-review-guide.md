# Architecture Review Guide

Architecture design review guide to help assess whether code architecture is sound and its design appropriate.

## SOLID principles checklist

### S - Single Responsibility Principle (SRP)

**Inspection points:**
- Does this class/module have only one reason to change?
- Do all methods in the class serve the same purpose?
- Could you describe this class to a nontechnical person in one sentence?

**Signals to recognize in code review:**
```
⚠️ Class name contains generic words such as "And", "Manager", "Handler", or "Processor"
⚠️ A class exceeds 200-300 lines of code
⚠️ A class has more than 5-7 public methods
⚠️ Different methods operate on completely different data
```

**Review questions:**
- "What responsibilities does this class have? Can it be split?"
- "If requirement X changes, which methods need changing? What if requirement Y changes?"

### O - Open-Closed Principle (OCP)

**Inspection points:**
- Must existing code be modified when adding features?
- Can new behavior be added by extension (inheritance, composition)?
- Are there many if/else or switch statements handling different types?

**Signals to recognize in code review:**
```
⚠️ switch/if-else chains handling different types
⚠️ Adding features requires modifying core classes
⚠️ Type checks (instanceof, typeof) scattered throughout the code
```

**Review questions:**
- "Which files need changes to add a new X type?"
- "Will this switch statement grow as new types are added?"

### L - Liskov Substitution Principle (LSP)

**Inspection points:**
- Can subclasses fully substitute for their base classes?
- Does a subclass change the expected behavior of a base class method?
- Do subclasses throw exceptions not declared by the base class?

**Signals to recognize in code review:**
```
⚠️ Explicit type casting
⚠️ Subclass method throws NotImplementedException
⚠️ Subclass method is empty or contains only return
⚠️ Code using a base class needs to check the concrete type
```

**Review questions:**
- "Would caller code need changes if a subclass replaced its base class?"
- "Does this method's behavior in the subclass conform to the base class contract?"

### I - Interface Segregation Principle (ISP)

**Inspection points:**
- Is the interface sufficiently small and focused?
- Are implementation classes forced to implement unnecessary methods?
- Do clients depend on methods they do not use?

**Signals to recognize in code review:**
```
⚠️ An interface has more than 5-7 methods
⚠️ Implementations contain empty methods or throw NotImplementedException
⚠️ Overly broad interface names (IManager, IService)
⚠️ Different clients use only some methods of an interface
```

**Review questions:**
- "Are all interface methods used by each implementation?"
- "Can this large interface be divided into smaller specialized interfaces?"

### D - Dependency Inversion Principle (DIP)

**Inspection points:**
- Do high-level modules depend on abstractions rather than concrete implementations?
- Is dependency injection used instead of directly creating objects with new?
- Are abstractions defined by high-level rather than low-level modules?

**Signals to recognize in code review:**
```
⚠️ High-level modules directly instantiate concrete low-level classes with new
⚠️ Imports of concrete implementations rather than interfaces/abstract classes
⚠️ Configuration and connection strings hardcoded in business logic
⚠️ Difficulty writing unit tests for a class
```

**Review questions:**
- "Can this class's dependencies be replaced with mocks in tests?"
- "How many places must change to replace the database/API implementation?"

---

## Recognizing architecture anti-patterns

### Critical anti-patterns

| Anti-pattern | Recognition signals | Impact |
|--------|----------|------|
| **Big Ball of Mud** | No clear module boundaries; any code may call any other code | Hard to understand, modify, and test |
| **God Object** | One class has too many responsibilities, knows too much, and does too much | High coupling; difficult reuse and testing |
| **Spaghetti code** | Confused control flow, goto or deep nesting, difficult execution tracing | Hard to understand and maintain |
| **Lava Flow** | Ancient code no one dares touch, lacking documentation and tests | Accumulating technical debt |

### Design anti-patterns

| Anti-pattern | Recognition signals | Recommendation |
|--------|----------|------|
| **Golden Hammer** | Use the same technology/pattern for every problem | Select a solution appropriate to the problem |
| **Overengineering (Gas Factory)** | Solve simple problems with complex solutions; misuse patterns | YAGNI principle; start simple and add complexity later |
| **Boat Anchor** | Unused code written because it "might be needed in the future" | Remove unused code; write it when needed |
| **Copy-paste programming** | Identical logic appears in multiple places | Extract common methods or modules |

### Review questions

```markdown
🔴 [blocking] "This class has 2000 lines of code; recommend splitting it into focused classes"
🟡 [important] "This logic is duplicated in three places; consider extracting a common method?"
💡 [suggestion] "This switch could be replaced by the Strategy pattern for easier extension"
```

---

## Evaluating coupling and cohesion

### Coupling types (best to worst)

| Type | Description | Example |
|------|------|------|
| **Message coupling** ✅ | Pass data through parameters | `calculate(price, quantity)` |
| **Data coupling** ✅ | Share simple data structures | `processOrder(orderDTO)` |
| **Stamp coupling** ⚠️ | Share complex structures but use only part | Pass entire User object but use only name |
| **Control coupling** ⚠️ | Pass control flags that influence behavior | `process(data, isAdmin=true)` |
| **Common coupling** ❌ | Share global variables | Multiple modules read/write the same global state |
| **Content coupling** ❌ | Directly access another module's internals | Directly manipulate another class's private properties |

### Cohesion types (best to worst)

| Type | Description | Quality |
|------|------|------|
| **Functional cohesion** | All elements perform a single task | ✅ Best |
| **Sequential cohesion** | Output becomes input to the next step | ✅ Good |
| **Communicational cohesion** | Operate on the same data | ⚠️ Acceptable |
| **Temporal cohesion** | Tasks executed at the same time | ⚠️ Poorer |
| **Logical cohesion** | Logically related but functionally different | ❌ Poor |
| **Coincidental cohesion** | No obvious relationship | ❌ Worst |

### Reference metrics

```yaml
Coupling metrics:
  CBO (coupling between objects):
    Good: < 5
    Warning: 5-10
    Danger: > 10

  Ce (efferent coupling):
    Description: number of external classes depended on
    Good: < 7

  Ca (afferent coupling):
    Description: number of classes depending on this class
    High values mean: large change impact; stability required

Cohesion metrics:
  LCOM4 (lack of cohesion in methods):
    1: Single responsibility ✅
    2-3: May need splitting ⚠️
    >3: Should split ❌
```

### Review questions

- "How many other modules does this module depend on? Can that be reduced?"
- "How many other places will changing this class affect?"
- "Do all methods in this class operate on the same data?"

---

## Layered architecture review

### Clean Architecture layer checks

```
┌─────────────────────────────────────┐
│         Frameworks & Drivers        │ ← Outermost layer: Web, DB, UI
├─────────────────────────────────────┤
│         Interface Adapters          │ ← Controllers、Gateways、Presenters
├─────────────────────────────────────┤
│          Application Layer          │ ← Use Cases、Application Services
├─────────────────────────────────────┤
│            Domain Layer             │ ← Entities、Domain Services
└─────────────────────────────────────┘
          ↑ Dependencies must only point inward ↑
```

### Dependency rule checks

**Core rule: source code dependencies must only point toward inner layers**

```typescript
// ❌ Violates dependency rule: Domain layer depends on Infrastructure
// domain/User.ts
import { MySQLConnection } from '../infrastructure/database';

// ✅ Correct: Domain layer defines interface, Infrastructure implements it
// domain/UserRepository.ts (interface)
interface UserRepository {
  findById(id: string): Promise<User>;
}

// infrastructure/MySQLUserRepository.ts (implementation)
class MySQLUserRepository implements UserRepository {
  findById(id: string): Promise<User> { /* ... */ }
}
```

### Review checklist

**Layer boundary checks:**
- [ ] Does the Domain layer have external dependencies (database, HTTP, filesystem)?
- [ ] Does the Application layer directly manipulate the database or call external APIs?
- [ ] Does the Controller contain business logic?
- [ ] Are there cross-layer calls (UI directly calls Repository)?

**Separation of concerns checks:**
- [ ] Is business logic separated from presentation logic?
- [ ] Is data access encapsulated in a dedicated layer?
- [ ] Is configuration and environment-related code centrally managed?

### Review questions

```markdown
🔴 [blocking] "The Domain entity directly imports a database connection, violating the dependency rule"
🟡 [important] "Controller contains business calculations; recommend moving them into the Service layer"
💡 [suggestion] "Consider dependency injection to decouple these components"
```

---

## Evaluating design pattern usage

### When to use design patterns

| Pattern | Suitable scenarios | Unsuitable scenarios |
|------|----------|------------|
| **Factory** | Need to create different object types determined at runtime | Only one type, or fixed type |
| **Strategy** | Algorithm must switch at runtime, multiple interchangeable behaviors | Only one algorithm, or it never changes |
| **Observer** | One-to-many dependencies, state changes must notify multiple objects | A simple direct call suffices |
| **Singleton** | A truly global unique instance is required, e.g. configuration management | Objects that can be passed through dependency injection |
| **Decorator** | Need to add responsibilities dynamically, avoiding inheritance explosion | Fixed responsibilities, no dynamic composition needed |

### Warning signs of overdesign

```
⚠️ Patternitis recognition signals:

1. A simple if/else replaced by Strategy + Factory + Registry
2. Interfaces with only one implementation
3. Abstraction layers added because they "might be needed in the future"
4. Code length substantially increases due to pattern usage
5. New team members need a long time to understand the structure
```

### Review principles

```markdown
✅ Correct pattern usage:
- Solves a real extensibility problem
- Makes code easier to understand and test
- Makes adding new features easier

❌ Excessive pattern usage:
- Using patterns for their own sake
- Adds unnecessary complexity
- Violates the YAGNI principle
```

### Review questions

- "What concrete problem does this pattern solve?"
- "What problems would the code have without this pattern?"
- "Does this abstraction layer provide more value than complexity?"

---

## Evaluating scalability and extensibility

### Extensibility checklist

**Functional extensibility:**
- [ ] Does adding features require modifying core code?
- [ ] Are extension points provided (hooks, plugins, events)?
- [ ] Is configuration externalized (configuration files, environment variables)?

**Data scalability:**
- [ ] Does the data model support new fields?
- [ ] Has data volume growth been considered?
- [ ] Do queries have appropriate indexes?

**Load scalability:**
- [ ] Can the system scale horizontally (add more instances)?
- [ ] Is there state dependence (session, local cache)?
- [ ] Are database connections pooled?

### Extension point design checks

```typescript
// ✅ Good extension design: use events/hooks
class OrderService {
  private hooks: OrderHooks;

  async createOrder(order: Order) {
    await this.hooks.beforeCreate?.(order);
    const result = await this.save(order);
    await this.hooks.afterCreate?.(result);
    return result;
  }
}

// ❌ Poor extension design: hardcode all behavior
class OrderService {
  async createOrder(order: Order) {
    await this.sendEmail(order);        // Hardcoded
    await this.updateInventory(order);  // Hardcoded
    await this.notifyWarehouse(order);  // Hardcoded
    return await this.save(order);
  }
}
```

### Review questions

```markdown
💡 [suggestion] "If new payment methods need support in the future, can this design be extended easily?"
🟡 [important] "This logic is hardcoded; consider configuration or the Strategy pattern?"
📚 [learning] "Event-driven architecture can make this feature easier to extend"
```

---

## Code structure best practices

### Directory organization

**Organize by feature/domain (recommended):**
```
src/
├── user/
│   ├── User.ts           (entity)
│   ├── UserService.ts    (service)
│   ├── UserRepository.ts (data access)
│   └── UserController.ts (API)
├── order/
│   ├── Order.ts
│   ├── OrderService.ts
│   └── ...
└── shared/
    ├── utils/
    └── types/
```

**Organize by technical layer (not recommended):**
```
src/
├── controllers/     ← Different domains mixed together
│   ├── UserController.ts
│   └── OrderController.ts
├── services/
├── repositories/
└── models/
```

### Naming convention checks

| Type | Convention | Example |
|------|------|------|
| Class name | PascalCase, noun | `UserService`, `OrderRepository` |
| Method name | camelCase, verb | `createUser`, `findOrderById` |
| Interface name | I prefix or no prefix | `IUserService` or `UserService` |
| Constant | UPPER_SNAKE_CASE | `MAX_RETRY_COUNT` |
| Private property | Underscore prefix or none | `_cache` or `#cache` |

### File size guidelines

```yaml
Recommended limits:
  Single file: < 300 lines
  Single function: < 50 lines
  Single class: < 200 lines
  Function parameters: < 4
  Nesting depth: < 4 levels

When limits are exceeded:
  - Consider splitting into smaller units
  - Use composition instead of inheritance
  - Extract helper functions or classes
```

### Review questions

```markdown
🟢 [nit] "Consider splitting this 500-line file by responsibility"
🟡 [important] "Recommend organizing directories by feature/domain rather than technical layer"
💡 [suggestion] "The function name `process` is not specific enough; consider `calculateOrderTotal`?"
```

---

## Quick reference checklist

### Five-minute architecture review

```markdown
□ Is the dependency direction correct? (Outer layers depend on inner layers)
□ Are there circular dependencies?
□ Is core business logic decoupled from frameworks/UI/databases?
□ Are SOLID principles followed?
□ Are there obvious anti-patterns?
```

### Red flags (must address)

```markdown
🔴 God Object - single class exceeds 1000 lines
🔴 Circular dependencies - A → B → C → A
🔴 Domain layer contains framework dependencies
🔴 Hardcoded configuration and secrets
🔴 External service calls without interfaces
```

### Yellow flags (recommended to address)

```markdown
🟡 Coupling between objects (CBO) > 10
🟡 More than five method parameters
🟡 Nesting depth exceeds four levels
🟡 Duplicate code blocks > 10 lines
🟡 Interface with only one implementation
```

---

## Recommended tools

| Tool | Purpose | Language support |
|------|------|----------|
| **SonarQube** | Code quality and coupling analysis | Multiple languages |
| **NDepend** | Dependency analysis, architecture rules | .NET |
| **JDepend** | Package dependency analysis | Java |
| **Madge** | Module dependency graph | JavaScript/TypeScript |
| **ESLint** | Code conventions and complexity checks | JavaScript/TypeScript |
| **CodeScene** | Technical debt and hotspot analysis | Multiple languages |

---

## References

- [Clean Architecture - Uncle Bob](https://blog.cleancoder.com/uncle-bob/2012/08/13/the-clean-architecture.html)
- [SOLID Principles in Code Review - JetBrains](https://blog.jetbrains.com/upsource/2015/08/31/what-to-look-for-in-a-code-review-solid-principles-2/)
- [Software Architecture Anti-Patterns](https://medium.com/@christophnissle/anti-patterns-in-software-architecture-3c8970c9c4f5)
- [Coupling and Cohesion in System Design](https://www.geeksforgeeks.org/system-design/coupling-and-cohesion-in-system-design/)
- [Design Patterns - Refactoring Guru](https://refactoring.guru/design-patterns)
