# NestJS Code Review Guide

> NestJS code review guide covering dependency injection and layered architecture, module organization, Guard/Interceptor/Pipe, DTO validation, error handling, circular dependencies, testing patterns, and other core topics.

## Contents

- [Dependency injection and layered architecture](#dependency-injection-and-layered-architecture)
- [Module organization](#module-organization)
- [Guard / Interceptor / Pipe](#guard--interceptor--pipe)
- [Validation patterns (DTO)](#validation-patterns-dto)
- [Error handling](#error-handling)
- [Circular dependencies](#circular-dependencies)
- [Testing patterns](#testing-patterns)
- [Review Checklist](#review-checklist)

---

## Dependency injection and layered architecture

### Three-layer architecture: Controller → Service → Repository

```typescript
// ❌ Inject ORM directly into Controller, bypassing Service layer
@Controller('users')
export class UsersController {
  constructor(private readonly prisma: PrismaService) {}

  @Get()
  findAll() {
    return this.prisma.user.findMany();
  }
}

// ✅ Controller → Service → Repository
@Controller('users')
export class UsersController {
  constructor(private readonly usersService: UsersService) {}

  @Get()
  findAll() {
    return this.usersService.findAll();
  }
}

@Injectable()
export class UsersService {
  constructor(private readonly usersRepo: UsersRepository) {}

  findAll() {
    return this.usersRepo.findAll();
  }
}
```

### Repositories should not inject each other

```typescript
// ❌ Repository imports another Repository — orchestration belongs in Service
@Injectable()
export class OrdersRepository {
  constructor(private readonly usersRepository: UsersRepository) {}
}

// ✅ Cross-Repository orchestration in Service
@Injectable()
export class OrdersService {
  constructor(
    private readonly ordersRepo: OrdersRepository,
    private readonly usersRepo: UsersRepository,
  ) {}
}
```

### God Service: split when dependencies exceed 8

```typescript
// ❌ Huge Service with 9 dependencies
@Injectable()
export class OrdersService {
  constructor(
    private readonly ordersRepo: OrdersRepository,
    private readonly usersRepo: UsersRepository,
    private readonly productsRepo: ProductsRepository,
    private readonly paymentsService: PaymentsService,
    private readonly mailerService: MailerService,
    private readonly inventoryService: InventoryService,
    private readonly discountService: DiscountService,
    private readonly taxService: TaxService,
    private readonly auditService: AuditService,
  ) {}
}

// ✅ Split into Use-Case Services (one operation per file)
@Injectable()
export class CreateOrderService {
  constructor(
    private readonly ordersRepo: OrdersRepository,
    private readonly paymentsService: PaymentsService,
  ) {}

  async execute(dto: CreateOrderDto) { /* ... */ }
}
```

### Symbol Token for dependency inversion

```typescript
// ❌ Direct dependence on concrete implementation — cannot replace in tests
@Injectable()
export class UsersService {
  constructor(private readonly repo: TypeOrmUserRepository) {}
}

// ✅ Interface + Symbol Token — replaceable with in-memory implementation
export const USER_REPOSITORY = Symbol('USER_REPOSITORY');

export interface UserRepository {
  findAll(): Promise<User[]>;
  findById(id: string): Promise<User | null>;
}

// module:
{
  provide: USER_REPOSITORY,
  useClass: TypeOrmUserRepository,
}

// service:
@Injectable()
export class UsersService {
  constructor(@Inject(USER_REPOSITORY) private readonly repo: UserRepository) {}
}
```

---

## Module organization

### Recommended four-layer structure

```
src/
  common/         ← Global technical infrastructure (Guards, Filters, Interceptors, Decorators)
  core/           ← Internal infrastructure (Config, Database, Queue configuration)
  integrations/   ← External service wrappers (Mailer, Storage, Stripe, SMS)
  modules/        ← Business logic organized by domain
    [feature]/
      dtos/
      repositories/
      services/
        internal/     ← Shared Service within module
        use-cases/    ← One file = one operation
      types/
      [feature].controller.ts
      [feature].module.ts
```

### Domain must be framework-independent

```typescript
// ❌ Domain Entity depends on NestJS — cannot test independently
import { Injectable } from '@nestjs/common';

@Injectable()
export class User {
  constructor(private readonly email: string) {}
}

// ✅ Domain is a pure class without framework decorators
export class User {
  private constructor(private readonly email: string) {}

  static create(email: string): User {
    return new User(email);
  }
}
```

### Key rules

- `common/` must **not involve business logic** — if it needs to know about "orders", it does not belong here
- `integrations/` wraps each external service; switching SendGrid → AWS SES changes only one directory
- Use **Use-Case Service** (one operation per file) rather than a huge `XxxService` with 15 methods

---

## Guard / Interceptor / Pipe

### Business logic should not reside in Guard

```typescript
// ❌ Query database and make business decisions in Guard
@Injectable()
export class OrderOwnershipGuard implements CanActivate {
  constructor(private readonly prisma: PrismaService) {}

  async canActivate(context: ExecutionContext): Promise<boolean> {
    const req = context.switchToHttp().getRequest();
    const order = await this.prisma.order.findUnique({
      where: { id: req.params.id },
    });
    if (order.userId !== req.user.id) {
      return false; // Data retrieval and business rules both in Guard
    }
    return true;
  }
}

// ✅ Guard only checks authorization (role/permissions)
@Injectable()
export class RolesGuard implements CanActivate {
  constructor(private readonly reflector: Reflector) {}

  canActivate(context: ExecutionContext): boolean {
    const requiredRoles = this.reflector.getAllAndOverride<string[]>('roles', [
      context.getHandler(),
      context.getClass(),
    ]);
    if (!requiredRoles) return true;
    const { user } = context.switchToHttp().getRequest();
    return requiredRoles.some((role) => user.roles?.includes(role));
  }
}
```

### Interceptor only for cross-cutting concerns

```typescript
// ❌ Execute business logic in Interceptor
@Injectable()
export class PricingInterceptor implements NestInterceptor {
  intercept(context: ExecutionContext, next: CallHandler) {
    // Calculate discount — not a cross-cutting concern!
    return next.handle().pipe(map(data => applyDiscount(data)));
  }
}

// ✅ Interceptor for logging, caching, response transformation, timing
@Injectable()
export class LoggingInterceptor implements NestInterceptor {
  intercept(context: ExecutionContext, next: CallHandler) {
    const now = Date.now();
    const req = context.switchToHttp().getRequest();
    return next.handle().pipe(
      tap(() => console.log(`${req.method} ${req.url} - ${Date.now() - now}ms`)),
    );
  }
}
```

### Global ValidationPipe must configure whitelist

```typescript
// ❌ No whitelist — extra properties in request body passed directly
async function bootstrap() {
  const app = await NestFactory.create(AppModule);
  await app.listen(3000);
}

// ✅ Global ValidationPipe + whitelist filters unknown properties
async function bootstrap() {
  const app = await NestFactory.create(AppModule);
  app.useGlobalPipes(
    new ValidationPipe({
      whitelist: true,
      forbidNonWhitelisted: true,
      transform: true,
    }),
  );
  await app.listen(3000);
}
```

---

## Validation patterns (DTO)

### @ValidateNested() must be paired with @Type()

```typescript
// ❌ Only @ValidateNested — nested object validation silently skipped!
export class CreateOrderDto {
  @ValidateNested()
  shipping: AddressDto;
}

// ✅ Use @ValidateNested and @Type together
import { Type } from 'class-transformer';

export class CreateOrderDto {
  @ValidateNested()
  @Type(() => AddressDto)
  shipping: AddressDto;

  @IsArray()
  @ValidateNested({ each: true })
  @Type(() => OrderItemDto)
  items: OrderItemDto[];
}
```

### Prohibit bare any Body

```typescript
// ❌ No DTO — no validation, type safety, or Swagger documentation
@Post()
create(@Body() body: any) {
  return this.service.create(body);
}

// ✅ Create DTO for each operation
export class CreateUserDto {
  @IsEmail()
  email: string;

  @IsString()
  @MinLength(2)
  @MaxLength(100)
  name: string;
}

@Post()
create(@Body() dto: CreateUserDto) {
  return this.service.create(dto);
}
```

### Create and Update should use different DTOs

```typescript
// ❌ PATCH also requires all fields — unreasonable API design
@Patch(':id')
update(@Body() dto: CreateUserDto) { /* all fields required */ }

// ✅ Update uses PartialType
export class UpdateUserDto extends PartialType(CreateUserDto) {}

@Patch(':id')
update(@Body() dto: UpdateUserDto) { /* all fields optional */ }
```

### Optional nested objects

```typescript
// ❌ Optional nested object missing @IsOptional
export class UpdateOrderDto {
  @ValidateNested()
  @Type(() => AddressDto)
  shipping?: AddressDto; // Still tries to validate when undefined
}

// ✅ @IsOptional + @ValidateNested + @Type
export class UpdateOrderDto {
  @IsOptional()
  @ValidateNested()
  @Type(() => AddressDto)
  shipping?: AddressDto;
}
```

---

## Error handling

### Do not swallow errors

```typescript
// ❌ catch { return null } — hides problem; caller cannot distinguish "not found" from "error occurred"
async findOne(id: string) {
  try {
    return await this.repo.findById(id);
  } catch (e) {
    return null;
  }
}

// ✅ Throw meaningful exception
async findOne(id: string): Promise<User> {
  const user = await this.repo.findById(id);
  if (!user) {
    throw new NotFoundException(`User ${id} not found`);
  }
  return user;
}
```

### Use built-in exception classes

```typescript
// ❌ Construct HTTP response manually
throw new HttpException('Bad request', 400);

// ✅ Use semantic built-in exceptions
throw new BadRequestException('Invalid email format');
throw new NotFoundException('User not found');
throw new ConflictException('Email already taken');
throw new ForbiddenException('Insufficient permissions');
throw new UnauthorizedException('Invalid credentials');
```

### Custom exception filters

```typescript
// ✅ Global exception filter — consistent response format
@Catch()
export class AllExceptionsFilter implements ExceptionFilter {
  private readonly logger = new Logger(AllExceptionsFilter.name);

  catch(exception: unknown, host: ArgumentsHost) {
    const ctx = host.switchToHttp();
    const response = ctx.getResponse();
    const request = ctx.getRequest();

    const status =
      exception instanceof HttpException
        ? exception.getStatus()
        : HttpStatus.INTERNAL_SERVER_ERROR;

    this.logger.error(`${request.method} ${request.url} - ${status}`, exception instanceof Error ? exception.stack : '');

    response.status(status).json({
      statusCode: status,
      timestamp: new Date().toISOString(),
      path: request.url,
    });
  }
}
```

---

## Circular dependencies

### Circular module references

```typescript
// ❌ Module A ↔ Module B
@Module({ imports: [UsersModule] })
export class OrdersModule {}

@Module({ imports: [OrdersModule] })
export class UsersModule {}

// ✅ Extract shared logic into third module
@Module({
  providers: [SharedService],
  exports: [SharedService],
})
export class SharedModule {}

@Module({ imports: [SharedModule] })
export class OrdersModule {}

@Module({ imports: [SharedModule] })
export class UsersModule {}
```

### forwardRef is a last resort

```typescript
// ⚠️ forwardRef indicates design problem — prefer redesign
@Module({
  imports: [forwardRef(() => UsersModule)],
})
export class OrdersModule {}

// ✅ Redesign to eliminate cycle:
// 1. Extract shared module
// 2. Use event-driven approach (EventEmitter) instead of direct calls
// 3. Lift shared logic to higher-level Service
```

---

## Testing patterns

### Use-Case can be tested without NestJS

```typescript
// ✅ No NestFactory needed — directly new
describe('CreateUserHandler', () => {
  let handler: CreateUserHandler;
  let repo: InMemoryUserRepository;

  beforeEach(() => {
    repo = new InMemoryUserRepository();
    handler = new CreateUserHandler(repo);
  });

  it('creates a user', async () => {
    const id = await handler.execute(
      new CreateUserCommand('user@example.com', 'Alice'),
    );
    expect(id).toBeDefined();
  });

  it('rejects duplicate email', async () => {
    await handler.execute(new CreateUserCommand('user@example.com', 'Alice'));
    await expect(
      handler.execute(new CreateUserCommand('user@example.com', 'Bob')),
    ).rejects.toThrow('already exists');
  });
});
```

### E2E tests should configure Pipes consistent with production

```typescript
describe('UsersController (e2e)', () => {
  let app: INestApplication;

  beforeAll(async () => {
    const moduleFixture = await Test.createTestingModule({
      imports: [AppModule],
    }).compile();

    app = moduleFixture.createNestApplication();
    // Must match global configuration in main.ts
    app.useGlobalPipes(
      new ValidationPipe({
        whitelist: true,
        forbidNonWhitelisted: true,
        transform: true,
      }),
    );
    await app.init();
  });

  it('/POST users - valid', () => {
    return request(app.getHttpServer())
      .post('/users')
      .send({ email: 'test@test.com', name: 'Test' })
      .expect(201);
  });

  it('/POST users - extra fields rejected', () => {
    return request(app.getHttpServer())
      .post('/users')
      .send({ email: 'test@test.com', name: 'Test', role: 'admin' })
      .expect(400);
  });
});
```

---

## Review Checklist

### Layered architecture

- [ ] ORM/Prisma not injected directly into Controller
- [ ] Business logic not in Controller
- [ ] No mutual Repository injection
- [ ] Service dependency count ≤ 8 (split into Use-Case if exceeded)

### Dependency injection

- [ ] Interface + Symbol Token used for replaceable dependencies
- [ ] No `forwardRef()` (if present, design documentation explains why)
- [ ] Scoped services not injected into Singleton

### Validation

- [ ] Each `@ValidateNested()` has corresponding `@Type()`
- [ ] Global `ValidationPipe({ whitelist: true, forbidNonWhitelisted: true })` configured
- [ ] No `@Body() body: any` — must use DTO
- [ ] Create and Update use different DTOs (`PartialType`)
- [ ] Array validation uses `{ each: true }`
- [ ] Optional nested objects use `@IsOptional()` + `@ValidateNested()` + `@Type()`

### Guard / Interceptor / Pipe

- [ ] Guard only performs authorization checks, does not query database
- [ ] Interceptor only for cross-cutting concerns (logging, caching, response transformation)
- [ ] Business rules in Service

### Error handling

- [ ] No `catch { return null }` — throw meaningful exceptions
- [ ] Use NestJS built-in exception classes
- [ ] Custom exception filters in `common/filters/`

### Modules

- [ ] No circular module references
- [ ] Domain Entity has no framework decorators (`@Injectable`, etc.)
- [ ] External service calls in `integrations/`

### Testing

- [ ] Use-Case Service testable without NestJS
- [ ] E2E tests configure global Pipes/Guards consistent with production
- [ ] Domain Entity has zero framework dependencies
